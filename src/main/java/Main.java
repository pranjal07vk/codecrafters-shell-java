import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Scanner;
import java.util.ArrayList;
import java.util.List;

public class Main {
    public static void main(String[] args) throws Exception {

        Scanner scanner = new Scanner(System.in);

        while (true) {
            System.out.print("$ ");
            String input = scanner.nextLine().trim();

            if (input.isEmpty()) {
                continue;
            }

            if (input.equals("exit") || input.equals("exit 0")) {
                break;
            }

            else if (input.startsWith("echo ")) {
                System.out.println(input.substring(5));
            }

            else if (input.startsWith("type ")) {
                String command = input.substring(5);

                if (command.equals("echo")  
                    || command.equals("exit")
                    || command.equals("type")) {
                    System.out.println(command + " is a shell builtin");
                } else {
                    String fullPath = findInPath(command);
                    if (fullPath != null) {
                        System.out.println(command + " is " + fullPath);
                    } else {
                        System.out.println(command + ": not found");
                    }
                }
            }

            else {
                // Split input by spaces to separate the command and its arguments
                String[] parts = input.split(" ");
                String command = parts[0];
                
                String fullPath = findInPath(command);

                if (fullPath != null) {
                    // Reconstruct the full command array for ProcessBuilder
                    // e.g., ["/usr/bin/custom_exe", "arg1", "arg2"]
                    List<String> commandWithArgs = new ArrayList<>();
                    commandWithArgs.add(fullPath);
                    for (int i = 1; i < parts.length; i++) {
                        commandWithArgs.add(parts[i]);
                    }

                    // Use ProcessBuilder to start the external process
                    ProcessBuilder pb = new ProcessBuilder(commandWithArgs);
                    
                    // Redirect standard streams so the program interacts with your shell's console
                    pb.inheritIO(); 
                    
                    Process process = pb.start();
                    process.waitFor(); // Wait for the external command to finish before prompting again
                } else {
                    System.out.println(input + ": command not found");
                }
            }
        }
    }

    // Helper method to look up a command in the system PATH
    private static String findInPath(String command) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null) return null;

        String[] directories = pathEnv.split(File.pathSeparator);

        for (String dir : directories) {
            File file = new File(dir, command);
            if (file.exists() && file.isFile() && file.canExecute()) {
                return file.getAbsolutePath();
            }
        }
        return null;
    }
}