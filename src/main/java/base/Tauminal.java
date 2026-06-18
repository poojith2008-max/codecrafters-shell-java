package base;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Scanner;

public class Tauminal {
    enum Stage {
        LOOP, READ, EXECUTE
    }

    Stage stage;
    Map<String, Integer> variables;
    Scanner scanner;
    private final Map<String, Procedure> COMMANDS = new HashMap<>();

    @FunctionalInterface
    interface Procedure {
        void run(String[] args);
    }

    public Tauminal() {
        this.stage = Stage.LOOP;
        this.variables = new HashMap<>();
        this.scanner = new Scanner(System.in);
        COMMANDS.put("exit", args -> System.exit(0));
        COMMANDS.put("echo", args -> System.out.println(String.join(" ", args)));
        COMMANDS.put("type", this::typeCommand);
        COMMANDS.put("pwd", args -> System.out.println(Paths.get("").toAbsolutePath()));
    }

    public void run() throws Exception {
        while (stage == Stage.LOOP) {
            stage = Stage.READ;
            String input = read();
            stage = Stage.EXECUTE;
            execute(input);
            stage = Stage.LOOP;
        }
    }

    public String read() {
        System.out.print("$ ");
        return scanner.nextLine();
    }

    public void execute(String command) throws Exception {
        // EVAL
        String[] tokens = command.split(" ");
        String commandName = tokens[0];
        String[] commandArgs = Arrays.copyOfRange(tokens, 1, tokens.length);

        // EXECUTE
        if (COMMANDS.containsKey(commandName)) {
            COMMANDS.get(commandName).run(commandArgs);
            return;
        }

        // Trying to execute executable
        String path = Main.getPath(commandName, Files::isExecutable);
        if (path == null) {
            System.out.println(commandName + ": command not found");
        } else {
            String[] execArgs = new String[commandArgs.length + 1];
            execArgs[0] = path;
            System.arraycopy(commandArgs, 0, execArgs, 1, commandArgs.length);
            Process process = Runtime.getRuntime().exec(execArgs);
            process.getInputStream().transferTo(System.out);
        }
    }

    // --- ALL COMMANDS ---
    void typeCommand(String[] args) {
        if (args.length != 1) {
            System.out.println("Invalid argument");
            return;
        }
        String target = args[0];
        if (COMMANDS.containsKey(target)) {
            System.out.println(target + " is a shell builtin");
            return;
        }
        String path = Main.getPath(target, Files::isExecutable);
        if (path != null) System.out.println(target + " is " + path);
        else System.out.println(target + ": not found");
    }

    // --- GETTERS & SETTERS ---
    public void set(String name, int value) {
        variables.put(name, value);
    }

    public int get(String name) {
        return variables.getOrDefault(name, 0);
    }
}
