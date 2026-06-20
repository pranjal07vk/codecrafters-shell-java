import java.io.File;
import java.io.PrintStream;
import java.io.FileOutputStream;
import java.util.Scanner;
import java.util.ArrayList;
import java.util.List;

public class Main {
    public static void main(String[] args) throws Exception {

        Scanner scanner = new Scanner(System.in);
        // Save the original standard output to restore it after builtin redirections
        PrintStream originalOut = System.out;

        while (true) {
            originalOut.print("$ ");
            String input = scanner.nextLine().trim();

            if (input.isEmpty()) {
                continue;
            }

            // Parse the input into distinct tokens/arguments correctly handling quotes and backslashes
            List<String> tokens = parseArguments(input);
            if (tokens.isEmpty()) {
                continue;
            }

            // --- REDIRECTION HANDLING ---
            String redirectFile = null;
            int redirectIndex = -1;

            // Scan tokens backwards or forwards to detect > or 1>
            for (int i = 0; i < tokens.size(); i++) {
                String token = tokens.get(i);
                if (token.equals(">") || token.equals("1>")) {
                    if (i + 1 < tokens.size()) {
                        redirectFile = tokens.get(i + 1);
                        redirectIndex = i;
                        break;
                    }
                }
            }

            // If a redirection operator was found, truncate the tokens list so the command ignores them
            List<String> cmdTokens = tokens;
            if (redirectIndex != -1) {
                cmdTokens = new ArrayList<>(tokens.subList(0, redirectIndex));
            }

            if (cmdTokens.isEmpty()) {
                continue;
            }

            String command = cmdTokens.get(0);

            // Set up redirection stream if requested (applies to builtins)
            PrintStream fileOut = null;
            if (redirectFile != null) {
                try {
                    File file = new File(redirectFile);
                    // Ensure parent directories exist
                    if (file.getParentFile() != null) {
                        file.getParentFile().mkdirs();
                    }
                    fileOut = new PrintStream(new FileOutputStream(file, false)); // false = overwrite mode
                } catch (Exception e) {
                    System.err.println("Shell error: Cannot write to file " + redirectFile);
                    continue;
                }
            }

            // --- COMMAND ROUTING ---
            if (command.equals("exit")) {
                if (fileOut != null) fileOut.close();
                break;
            }

            else if (command.equals("echo")) {
                List<String> echoArgs = cmdTokens.subList(1, cmdTokens.size());
                String output = String.join(" ", echoArgs);
                if (fileOut != null) {
                    fileOut.println(output);
                } else {
                    originalOut.println(output);
                }
            }

            else if (command.equals("pwd")) {
                String output = System.getProperty("user.dir");
                if (fileOut != null) {
                    fileOut.println(output);
                } else {
                    originalOut.println(output);
                }
            }

            else if (command.equals("cd")) {
                if (cmdTokens.size() < 2) continue;
                String targetPath = cmdTokens.get(1);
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
                        System.err.println("cd: " + originalTarget + ": No such file or directory");
                    }
                } catch (Exception e) {
                    System.err.println("cd: " + originalTarget + ": No such file or directory");
                }
            }

            else if (command.equals("type")) {
                if (cmdTokens.size() < 2) continue;
                String targetCmd = cmdTokens.get(1);
                String output;

                if (targetCmd.equals("echo")  
                    || targetCmd.equals("exit")
                    || targetCmd.equals("type")
                    || targetCmd.equals("pwd")
                    || targetCmd.equals("cd")) {
                    output = targetCmd + " is a shell builtin";
                } else {
                    String fullPath = findInPath(targetCmd);
                    if (fullPath != null) {
                        output = targetCmd + " is " + fullPath;
                    } else {
                        output = targetCmd + ": not found";
                    }
                }

                if (fileOut != null) {
                    fileOut.println(output);
                } else {
                    originalOut.println(output);
                }
            }

            else {
                // External System Binaries (e.g., cat, ls)
                String fullPath = findInPath(command);

                if (fullPath != null) {
                    if (command.contains(" ") || command.contains(File.separator)) {
                        cmdTokens.set(0, fullPath);
                    }

                    ProcessBuilder pb = new ProcessBuilder(cmdTokens);
                    pb.directory(new File(System.getProperty("user.dir")));
                    
                    if (redirectFile != null) {
                        // Redirect standard output to the file
                        pb.redirectOutput(new File(redirectFile));
                        // Standard error remains bound to the console
                        pb.redirectError(ProcessBuilder.Redirect.INHERIT);
                        pb.redirectInput(ProcessBuilder.Redirect.INHERIT);
                    } else {
                        pb.inheritIO();
                    }
                    
                    Process process = pb.start();
                    process.waitFor();
                } else {
                    System.err.println(command + ": command not found");
                }
            }

            // Cleanup stream assets for the next cycle loop
            if (fileOut != null) {
                fileOut.close();
            }
        }
    }

    /**
     * Parses a command line string into a list of arguments, respecting single quotes, double quotes, and backslashes.
     */
    private static List<String> parseArguments(String input) {
        List<String> tokens = new ArrayList<>();
        StringBuilder currentToken = new StringBuilder();
        
        char currentQuote = '\0'; 
        boolean contentAdded = false; 

        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);

            if (currentQuote == '\0') {
                if (c == '\\') {
                    if (i + 1 < input.length()) {
                        i++; 
                        currentToken.append(input.charAt(i));
                        contentAdded = true;
                    }
                } else if (c == '\'' || c == '"') {
                    currentQuote = c;
                    contentAdded = true; 
                } else if (c == ' ') {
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
                if (c == currentQuote) {
                    currentQuote = '\0'; 
                } else if (currentQuote == '"' && c == '\\') {
                    if (i + 1 < input.length()) {
                        char nextChar = input.charAt(i + 1);
                        if (nextChar == '"' || nextChar == '\\' || nextChar == '$' || nextChar == '`') {
                            i++; 
                            currentToken.append(nextChar); 
                        } else {
                            currentToken.append(c); 
                        }
                    } else {
                        currentToken.append(c);
                    }
                } else {
                    currentToken.append(c);
                }
            }
        }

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