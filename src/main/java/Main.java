import java.io.*;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class Main {

    static class Job {
        int jobId;
        Process process;
        long pid;
        String command;

        Job(int jobId, Process process, long pid, String command) {
            this.jobId = jobId;
            this.process = process;
            this.pid = pid;
            this.command = command;
        }
    }

    private static final List<Job> activeJobs = new ArrayList<>();
    private static final Set<Integer> finishedJobIds = ConcurrentHashMap.newKeySet();
    private static final Set<String> builtinCommands = new HashSet<>();
    static {
        fillBuiltinCommands(builtinCommands);
    }

    private static boolean isJobDone(Job job) {
        return finishedJobIds.contains(job.jobId) || !job.process.isAlive();
    }

    private static void sortJobs() {
        activeJobs.sort(Comparator.comparingInt(j -> j.jobId));
    }

    private static String getMarker(Job job) {
        int index = activeJobs.indexOf(job);
        if (index == -1) return " ";
        if (index == activeJobs.size() - 1) return "+";
        if (index == activeJobs.size() - 2) return "-";
        return " ";
    }

    private static void printJob(Job job, String marker, String status, PrintStream out) {
        String paddedStatus = String.format("%-24s", status);
        String cmdPart = job.command;
        if (status.equals("Running")) cmdPart += " &";
        out.printf("[%d]%s  %s%s%n", job.jobId, marker, paddedStatus, cmdPart);
    }

    private static void reapFinishedJobs() {
        sortJobs();
        List<Job> finished = new ArrayList<>();

        for (Job job : activeJobs) {
            if (isJobDone(job)) finished.add(job);
        }

        for (Job job : finished) {
            printJob(job, getMarker(job), "Done", System.out);
            activeJobs.remove(job);
            finishedJobIds.remove(job.jobId);
        }
    }

    private static void listJobs(PrintStream out) {
        sortJobs();
        List<Job> finished = new ArrayList<>();

        for (Job job : activeJobs) {
            if (!isJobDone(job)) {
                printJob(job, getMarker(job), "Running", out);
            } else {
                printJob(job, getMarker(job), "Done", out);
                finished.add(job);
            }
        }

        activeJobs.removeAll(finished);
        for (Job job : finished) {
            finishedJobIds.remove(job.jobId);
        }
    }

    private static void executeBuiltin(List<String> cmdTokens, PrintStream out,
                                       PrintStream err, Path currpath,
                                       Set<String> builtinCommands) {
        String cmd = cmdTokens.get(0);
        String firstArg = cmdTokens.size() > 1 ? cmdTokens.get(1) : null;

        switch (cmd) {
            case "exit":
                System.exit(0);
                break;
            case "echo":
                echo(cmdTokens, out);
                break;
            case "type":
                type(builtinCommands, firstArg, out);
                break;
            case "pwd":
                out.println(currpath.toAbsolutePath());
                break;
            case "cd":
                changeDirectory(firstArg, currpath, err);
                break;
            case "jobs":
                listJobs(out);
                break;
        }
    }

    private static Optional<Path> getValidPath(String input) {
        String[] path = Optional.ofNullable(System.getenv("PATH")).orElse("").split(File.pathSeparator);

        for (String dir : path) {
            Optional<Path> filePath = getFile(input, dir);
            if (filePath.isPresent()) return filePath;
        }
        return Optional.empty();
    }

    private static Optional<Path> getFile(final String fileName, final String dir) {
        Path path = Paths.get(dir, fileName);
        return path.toFile().exists() && path.toFile().canExecute()
                ? Optional.of(path)
                : Optional.empty();
    }

    public static void executeScript(List<String> tokens,
                                     String stdoutFile, boolean stdoutAppend,
                                     String stderrFile, boolean stderrAppend,
                                     boolean isBackground, String commandStr,
                                     Path currpath) {

        ProcessBuilder processBuilder = new ProcessBuilder(tokens);
        processBuilder.directory(currpath.toAbsolutePath().toFile());

        if (stdoutFile != null) {
            File file = new File(stdoutFile);
            File parent = file.getParentFile();
            if (parent != null) {
                parent.mkdirs();
            }
            processBuilder.redirectOutput(stdoutAppend
                    ? ProcessBuilder.Redirect.appendTo(file)
                    : ProcessBuilder.Redirect.to(file));
        } else {
            processBuilder.redirectOutput(ProcessBuilder.Redirect.INHERIT);
        }

        if (stderrFile != null) {
            File file = new File(stderrFile);
            File parent = file.getParentFile();
            if (parent != null) {
                parent.mkdirs();
            }
            processBuilder.redirectError(stderrAppend
                    ? ProcessBuilder.Redirect.appendTo(file)
                    : ProcessBuilder.Redirect.to(file));
        } else {
            processBuilder.redirectError(ProcessBuilder.Redirect.INHERIT);
        }

        processBuilder.redirectInput(ProcessBuilder.Redirect.INHERIT);

        try {
            Process process = processBuilder.start();

            if (isBackground) {
                int jobId = 1;
                while (true) {
                    boolean found = false;
                    for (Job j : activeJobs) {
                        if (j.jobId == jobId) {
                            found = true;
                            break;
                        }
                    }
                    if (!found) {
                        break;
                    }
                    jobId++;
                }

                Job job = new Job(jobId, process, process.pid(), commandStr);
                activeJobs.add(job);
                final int jId = jobId;
                process.onExit().thenAccept(p -> finishedJobIds.add(jId));
                System.out.printf("[%d] %d%n", jobId, process.pid());
            } else {
                process.waitFor();
            }

        } catch (IOException | InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    private static void executePipeline(List<String> tokens, Path currpath) {
        boolean isBackground = false;
        if (!tokens.isEmpty()) {
            String lastToken = tokens.get(tokens.size() - 1);
            if (lastToken.equals("&")) {
                isBackground = true;
                tokens.remove(tokens.size() - 1);
            } else if (lastToken.endsWith("&")) {
                isBackground = true;
                tokens.set(tokens.size() - 1, lastToken.substring(0, lastToken.length() - 1));
            }
        }

        List<List<String>> stages = new ArrayList<>();
        List<String> currentStage = new ArrayList<>();

        for (String token : tokens) {
            if (token.equals("|")) {
                if (!currentStage.isEmpty()) {
                    stages.add(currentStage);
                    currentStage = new ArrayList<>();
                }
            } else {
                currentStage.add(token);
            }
        }
        if (!currentStage.isEmpty()) {
            stages.add(currentStage);
        }

        if (stages.isEmpty()) return;

        List<ProcessBuilder> builders = new ArrayList<>();

        for (int idx = 0; idx < stages.size(); idx++) {
            List<String> stageTokens = stages.get(idx);
            
            String stdoutFile = null;
            boolean stdoutAppend = false;
            String stderrFile = null;
            boolean stderrAppend = false;
            List<String> cmdTokens = new ArrayList<>();

            for (int i = 0; i < stageTokens.size(); i++) {
                String token = stageTokens.get(i);
                if (token.equals(">") || token.equals("1>")) {
                    stdoutFile = stageTokens.get(++i);
                } else if (token.equals(">>") || token.equals("1>>")) {
                    stdoutFile = stageTokens.get(++i);
                    stdoutAppend = true;
                } else if (token.equals("2>")) {
                    stderrFile = stageTokens.get(++i);
                } else if (token.equals("2>>")) {
                    stderrFile = stageTokens.get(++i);
                    stderrAppend = true;
                } else {
                    cmdTokens.add(token);
                }
            }

            if (cmdTokens.isEmpty()) {
                continue;
            }

            ProcessBuilder pb;
            String firstCmd = cmdTokens.get(0);
            if (builtinCommands.contains(firstCmd)) {
                String javaExe = System.getProperty("java.home") + File.separator + "bin" + File.separator + "java";
                String classPath = System.getProperty("java.class.path");

                List<String> subshellArgs = new ArrayList<>();
                subshellArgs.add(javaExe);
                subshellArgs.add("--enable-preview");
                subshellArgs.add("-cp");
                subshellArgs.add(classPath);
                subshellArgs.add("Main");
                subshellArgs.addAll(cmdTokens);

                pb = new ProcessBuilder(subshellArgs);
            } else {
                Optional<Path> exePathOpt = getValidPath(firstCmd);
                if (!exePathOpt.isPresent()) {
                    System.err.printf("%s: command not found%n", firstCmd);
                    return;
                }
                cmdTokens.set(0, exePathOpt.get().toAbsolutePath().toString());
                pb = new ProcessBuilder(cmdTokens);
            }
            pb.directory(currpath.toAbsolutePath().toFile());

            if (idx == 0) {
                pb.redirectInput(ProcessBuilder.Redirect.INHERIT);
            }
            if (idx == stages.size() - 1) {
                if (stdoutFile != null) {
                    File file = new File(stdoutFile);
                    File parent = file.getParentFile();
                    if (parent != null) {
                        parent.mkdirs();
                    }
                    pb.redirectOutput(stdoutAppend
                            ? ProcessBuilder.Redirect.appendTo(file)
                            : ProcessBuilder.Redirect.to(file));
                } else {
                    pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                }
            }
            
            if (stderrFile != null) {
                File file = new File(stderrFile);
                File parent = file.getParentFile();
                if (parent != null) {
                    parent.mkdirs();
                }
                pb.redirectError(stderrAppend
                        ? ProcessBuilder.Redirect.appendTo(file)
                        : ProcessBuilder.Redirect.to(file));
            } else {
                pb.redirectError(ProcessBuilder.Redirect.INHERIT);
            }

            builders.add(pb);
        }

        if (builders.isEmpty()) return;

        if (isBackground) {
            try {
                List<Process> processes = ProcessBuilder.startPipeline(builders);
                Process lastProcess = processes.get(processes.size() - 1);
                int jobId = 1;
                while (true) {
                    boolean found = false;
                    for (Job j : activeJobs) {
                        if (j.jobId == jobId) {
                            found = true;
                            break;
                        }
                    }
                    if (!found) {
                        break;
                    }
                    jobId++;
                }
                Job job = new Job(jobId, lastProcess, lastProcess.pid(), "pipeline");
                activeJobs.add(job);
                final int jId = jobId;
                lastProcess.onExit().thenAccept(p -> finishedJobIds.add(jId));
                System.out.printf("[%d] %d%n", jobId, lastProcess.pid());
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        } else {
            try {
                List<Process> processes = ProcessBuilder.startPipeline(builders);
                processes.get(processes.size() - 1).waitFor();
            } catch (IOException | InterruptedException e) {
                throw new RuntimeException(e);
            }
        }
    }

    public static void main(String[] args) {
        Path currpath = Paths.get("");

        if (args.length > 0) {
            String cmd = args[0];
            String firstArg = args.length > 1 ? args[1] : null;
            List<String> cmdTokens = Arrays.asList(args);

            if (builtinCommands.contains(cmd)) {
                switch (cmd) {
                    case "exit":
                        System.exit(0);
                        break;
                    case "echo":
                        echo(cmdTokens, System.out);
                        break;
                    case "type":
                        type(builtinCommands, firstArg, System.out);
                        break;
                    case "pwd":
                        System.out.println(currpath.toAbsolutePath());
                        break;
                    case "cd":
                        changeDirectory(firstArg, currpath, System.err);
                        break;
                    case "jobs":
                        listJobs(System.out);
                        break;
                }
            }
            System.exit(0);
        }

        Scanner scanner = new Scanner(System.in);

        while (true) {
            reapFinishedJobs();
            System.out.print("$ ");

            String input = scanner.nextLine();
            List<String> tokens = tokenize(input);

            if (tokens.isEmpty()) continue;

            if (tokens.contains("|")) {
                executePipeline(tokens, currpath);
                continue;
            }

            String stdoutFile = null;
            boolean stdoutAppend = false;
            String stderrFile = null;
            boolean stderrAppend = false;

            List<String> cmdTokens = new ArrayList<>();

            for (int i = 0; i < tokens.size(); i++) {
                String token = tokens.get(i);

                if (token.equals(">") || token.equals("1>")) {
                    stdoutFile = tokens.get(++i);
                } else if (token.equals(">>") || token.equals("1>>")) {
                    stdoutFile = tokens.get(++i);
                    stdoutAppend = true;
                } else if (token.equals("2>")) {
                    stderrFile = tokens.get(++i);
                } else if (token.equals("2>>")) {
                    stderrFile = tokens.get(++i);
                    stderrAppend = true;
                } else {
                    cmdTokens.add(token);
                }
            }

            if (cmdTokens.isEmpty()) continue;

            boolean isBackground = false;
            String lastToken = cmdTokens.get(cmdTokens.size() - 1);

            if (lastToken.equals("&")) {
                isBackground = true;
                cmdTokens.remove(cmdTokens.size() - 1);
            } else if (lastToken.endsWith("&")) {
                isBackground = true;
                cmdTokens.set(cmdTokens.size() - 1,
                        lastToken.substring(0, lastToken.length() - 1));
            }

            if (cmdTokens.isEmpty()) continue;

            String commandStr = String.join(" ", cmdTokens);

            String cmd = cmdTokens.get(0);
            String firstArg = cmdTokens.size() > 1 ? cmdTokens.get(1) : null;

            if (builtinCommands.contains(cmd)) {
                PrintStream out = System.out;
                PrintStream err = System.err;
                FileOutputStream outFos = null;
                FileOutputStream errFos = null;

                try {
                    if (stdoutFile != null) {
                        File file = new File(stdoutFile);
                        File parent = file.getParentFile();
                        if (parent != null) {
                            parent.mkdirs();
                        }
                        outFos = new FileOutputStream(file, stdoutAppend);
                        out = new PrintStream(outFos);
                    }
                    if (stderrFile != null) {
                        File file = new File(stderrFile);
                        File parent = file.getParentFile();
                        if (parent != null) {
                            parent.mkdirs();
                        }
                        errFos = new FileOutputStream(file, stderrAppend);
                        err = new PrintStream(errFos);
                    }

                    switch (cmd) {
                        case "exit":
                            System.exit(0);
                            break;
                        case "echo":
                            echo(cmdTokens, out);
                            break;
                        case "type":
                            type(builtinCommands, firstArg, out);
                            break;
                        case "pwd":
                            out.println(currpath.toAbsolutePath());
                            break;
                        case "cd":
                            currpath = changeDirectory(firstArg, currpath, err);
                            break;
                        case "jobs":
                            listJobs(out);
                            break;
                    }
                } catch (FileNotFoundException e) {
                    System.err.println(e.getMessage());
                } finally {
                    if (outFos != null) {
                        out.close();
                    }
                    if (errFos != null) {
                        err.close();
                    }
                }
            } else {
                execute(cmdTokens, stdoutFile, stdoutAppend, stderrFile,
                        stderrAppend, isBackground, commandStr, currpath);
            }
        }
    }

    private static void echo(List<String> tokens, PrintStream out) {
        for (int i = 1; i < tokens.size(); i++) {
            out.print(tokens.get(i));
            if (i < tokens.size() - 1) out.print(" ");
        }
        out.println();
    }

    private static List<String> tokenize(String input) {
        List<String> tokens = new ArrayList<>();
        StringBuilder currentToken = new StringBuilder();
        boolean insideSingleQuote = false;
        boolean insideDoubleQuote = false;
        boolean inToken = false;

        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);

            if (insideSingleQuote) {
                if (c == '\'') {
                    insideSingleQuote = false;
                } else {
                    currentToken.append(c);
                }
            } else if (insideDoubleQuote) {
                if (c == '"') {
                    insideDoubleQuote = false;
                } else if (c == '\\') {
                    if (i + 1 < input.length()) {
                        char next = input.charAt(i + 1);
                        if (next == '$' || next == '`' || next == '"' || next == '\\' || next == '\n') {
                            currentToken.append(next);
                            i++;
                        } else {
                            currentToken.append(c);
                        }
                    } else {
                        currentToken.append(c);
                    }
                } else {
                    currentToken.append(c);
                }
            } else {
                if (c == '\'') {
                    insideSingleQuote = true;
                    inToken = true;
                } else if (c == '"') {
                    insideDoubleQuote = true;
                    inToken = true;
                } else if (c == '\\') {
                    if (i + 1 < input.length()) {
                        char next = input.charAt(i + 1);
                        currentToken.append(next);
                        i++;
                    } else {
                        currentToken.append(c);
                    }
                    inToken = true;
                } else if (c == ' ') {
                    if (inToken) {
                        tokens.add(currentToken.toString());
                        currentToken.setLength(0);
                        inToken = false;
                    }
                } else {
                    currentToken.append(c);
                    inToken = true;
                }
            }
        }

        if (inToken) {
            tokens.add(currentToken.toString());
        }

        return tokens;
    }

    private static void fillBuiltinCommands(Set<String> builtinCommands) {
        builtinCommands.add("exit");
        builtinCommands.add("echo");
        builtinCommands.add("type");
        builtinCommands.add("pwd");
        builtinCommands.add("cd");
        builtinCommands.add("jobs");
    }

    private static void execute(List<String> tokens,
                                String stdoutFile, boolean stdoutAppend,
                                String stderrFile, boolean stderrAppend,
                                boolean isBackground, String commandStr,
                                Path currpath) {

        getValidPath(tokens.get(0))
                .ifPresentOrElse(
                        path -> executeScript(tokens, stdoutFile, stdoutAppend,
                                stderrFile, stderrAppend, isBackground,
                                commandStr, currpath),
                        () -> System.err.printf("%s: command not found%n",
                                tokens.get(0))
                );
    }

    private static void type(Set<String> st, String argument, PrintStream out) {
        if (st.contains(argument)) {
            out.printf("%s is a shell builtin%n", argument);
            return;
        }

        Optional<Path> path = getValidPath(argument);

        if (path.isPresent()) {
            out.printf("%s is %s%n", argument, path.get());
        } else {
            out.printf("%s: not found%n", argument);
        }
    }

    private static Path changeDirectory(String arguments, Path currpath, PrintStream out) {
        if (arguments == null) return currpath;

        if ("~".equals(arguments.trim())) {
            arguments = System.getenv("HOME");
            if (arguments == null || arguments.isEmpty()) {
                arguments = System.getProperty("user.home");
            }
        }

        Path newPath = currpath.resolve(arguments).toAbsolutePath().normalize();

        if (newPath.toFile().exists()) {
            return newPath;
        } else {
            out.printf("cd: %s: No such file or directory%n", arguments);
            return currpath;
        }
    }
}