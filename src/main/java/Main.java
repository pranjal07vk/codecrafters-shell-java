import java.io.File;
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

            else if (input.equals("pwd")) {
                System.out.println(System.getProperty("user.dir"));
            }

            // 1. Handle "cd" command execution
            else if (input.startsWith("cd ")) {

                String targetPath = input.substring(3).trim();

                if (targetPath.equals("~")) {
                    targetPath = System.getProperty("user.home");
                }

                File currentDir = new File(System.getProperty("user.dir"));

                File destination;

                if (new File(targetPath).isAbsolute()) {
                    destination = new File(targetPath);
                } else {
                    destination = new File(currentDir, targetPath);
                }

                try {
                    destination = destination.getCanonicalFile();

                    if (destination.exists() && destination.isDirectory()) {
                        System.setProperty("user.dir",
                        destination.getAbsolutePath());
                    } else {
                        System.out.println(
                        "cd: " + targetPath +
                        ": No such file or directory");
                    }

                } catch (Exception e) {
                    System.out.println(
                    "cd: " + targetPath +
                    ": No such file or directory");
                }
            }

            else if (input.startsWith("type ")) {
                String command = input.substring(5);

                // 2. Add "cd" to the recognized builtins list
                if (command.equals("echo")  
                    || command.equals("exit")
                    || command.equals("type")
                    || command.equals("pwd")
                    || command.equals("cd")) {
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
                String[] parts = input.split(" ");
                String command = parts[0];
                
                String fullPath = findInPath(command);

                if (fullPath != null) {
                    List<String> commandWithArgs = new ArrayList<>();
                    commandWithArgs.add(command); 
                    
                    for (int i = 1; i < parts.length; i++) {
                        commandWithArgs.add(parts[i]);
                    }

                    ProcessBuilder pb = new ProcessBuilder(commandWithArgs);
                    
                    // 3. Keep ProcessBuilder in sync with our updated working directory
                    pb.directory(new File(System.getProperty("user.dir")));
                    
                    pb.inheritIO(); 
                    
                    Process process = pb.start();
                    process.waitFor();
                } else {
                    System.out.println(input + ": command not found");
                }
            }
        }
    }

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