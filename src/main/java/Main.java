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

            // Parse the input into distinct tokens/arguments correctly handling single and double quotes
            List<String> tokens = parseArguments(input);
            if (tokens.isEmpty()) {
                continue;
            }

            String command = tokens.get(0);

            if (command.equals("exit")) {
                break;
            }

            else if (command.equals("echo")) {
                List<String> echoArgs = tokens.subList(1, tokens.size());
                System.out.println(String.join(" ", echoArgs));
            }

            else if (command.equals("pwd")) {
                System.out.println(System.getProperty("user.dir"));
            }

            else if (command.equals("cd")) {
                if (tokens.size() < 2) continue;
                String targetPath = tokens.get(1);
                String originalTarget = targetPath;

                if (targetPath.equals("~")) {
                    targetPath = System.getenv("HOME");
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
                        System.setProperty("user.dir", destination.getAbsolutePath());
                    } else {
                        System.out.println("cd: " + originalTarget + ": No such file or directory");
                    }
                } catch (Exception e) {
                    System.out.println("cd: " + originalTarget + ": No such file or directory");
                }
            }

            else if (command.equals("type")) {
                if (tokens.size() < 2) continue;
                String targetCmd = tokens.get(1);

                if (targetCmd.equals("echo")  
                    || targetCmd.equals("exit")
                    || targetCmd.equals("type")
                    || targetCmd.equals("pwd")
                    || targetCmd.equals("cd")) {
                    System.out.println(targetCmd + " is a shell builtin");
                } else {
                    String fullPath = findInPath(targetCmd);
                    if (fullPath != null) {
                        System.out.println(targetCmd + " is " + fullPath);
                    } else {
                        System.out.println(targetCmd + ": not found");
                    }
                }
            }

            else {
                String fullPath = findInPath(command);

                if (fullPath != null) {
                    ProcessBuilder pb = new ProcessBuilder(tokens);
                    pb.directory(new File(System.getProperty("user.dir")));
                    pb.inheritIO(); 
                    
                    Process process = pb.start();
                    process.waitFor();
                } else {
                    System.out.println(command + ": command not found");
                }
            }
        }
    }

    /**
     * Parses a command line string into a list of arguments, respecting single and double quotes.
     */
    private static List<String> parseArguments(String input) {
        List<String> tokens = new ArrayList<>();
        StringBuilder currentToken = new StringBuilder();
        
        // Keeps track of the active quote block: '\0' means unquoted, '\'' is single, '"' is double
        char currentQuote = '\0'; 
        boolean contentAdded = false; 

        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);

            if (currentQuote == '\0') {
                // If we aren't inside quotes, check if we're opening a new quote block
                if (c == '\'' || c == '"') {
                    currentQuote = c;
                    contentAdded = true; 
                } else if (c == ' ') {
                    // Space outside quotes ends the current token
                    if (contentAdded || currentToken.length() > 0) {
                        tokens.add(currentToken.toString());
                        currentToken.setLength(0);
                        contentAdded = false;
                    }
                } else {
                    currentToken.append(c);
                    contentAdded = true;
                }
            } else {
                // If we are currently inside a quote block, check if this character closes it
                if (c == currentQuote) {
                    currentQuote = '\0'; // Return to unquoted state
                } else {
                    // Treat everything else (including alternative quotes and spaces) as literal characters
                    currentToken.append(c);
                }
            }
        }

        // Flush out any remaining token buffer content
        if (contentAdded || currentToken.length() > 0) {
            tokens.add(currentToken.toString());
        }

        return tokens;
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