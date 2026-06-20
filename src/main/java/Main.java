import java.io.File;
import java.io.PrintStream;
import java.io.FileOutputStream;
import java.util.Scanner;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

public class Main {
    // Helper class to store background job metadata
    private static class BackgroundJob {
        int id;
        Process process; // Store Process instance to dynamically poll lifetime status
        String status;
        String commandString;

        BackgroundJob(int id, Process process, String status, String commandString) {
            this.id = id;
            this.process = process;
            this.status = status;
            this.commandString = commandString;
        }
    }

    // Global list of active background jobs
    private static final List<BackgroundJob> activeJobs = new ArrayList<>();

    public static void main(String[] args) throws Exception {

        Scanner scanner = new Scanner(System.in);
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;

        while (true) {
            // --- AUTOMATIC REAPING POINT ---
            // Check and print completed jobs immediately before showing the prompt
            reapCompletedJobs(originalOut, true);

            originalOut.print("$ ");
            String input = scanner.nextLine().trim();

            if (input.isEmpty()) {
                continue;
            }

            // Keep the original command string intact before breaking it up into tokens
            String rawCommandString = input;

            // Parse the input into distinct tokens/arguments correctly handling quotes and backslashes
            List<String> tokens = parseArguments(input);
            if (tokens.isEmpty()) {
                continue;
            }

            // --- BACKGROUND JOB CHECK ---
            boolean isBackground = false;
            if (tokens.get(tokens.size() - 1).equals("&")) {
                isBackground = true;
                tokens.remove(tokens.size() - 1);
            }

            if (tokens.isEmpty()) {
                continue;
            }

            // --- PIPELINE DETECTOR ---
            int pipeIndex = -1;
            for (int i = 0; i < tokens.size(); i++) {
                if (tokens.get(i).equals("|")) {
                    pipeIndex = i;
                    break;
                }
            }

            // Handle the commands pipeline if '|' is present
            if (pipeIndex != -1) {
                List<String> leftCmdTokens = new ArrayList<>(tokens.subList(0, pipeIndex));
                List<String> rightCmdTokens = new ArrayList<>(tokens.subList(pipeIndex + 1, tokens.size()));

                if (leftCmdTokens.isEmpty() || rightCmdTokens.isEmpty()) {
                    originalErr.println("Shell error: Invalid pipeline configuration");
                    continue;
                }

                String leftFullPath = findInPath(leftCmdTokens.get(0));
                String rightFullPath = findInPath(rightCmdTokens.get(0));

                if (leftFullPath == null) {
                    originalErr.println(leftCmdTokens.get(0) + ": command not found");
                    continue;
                }
                if (rightFullPath == null) {
                    originalErr.println(rightCmdTokens.get(0) + ": command not found");
                    continue;
                }

                leftCmdTokens.set(0, leftFullPath);
                rightCmdTokens.set(0, rightFullPath);

                ProcessBuilder pbLeft = new ProcessBuilder(leftCmdTokens);
                ProcessBuilder pbRight = new ProcessBuilder(rightCmdTokens);

                pbLeft.directory(new File(System.getProperty("user.dir")));
                pbRight.directory(new File(System.getProperty("user.dir")));

                // Standard error and standard inputs are inherited natively
                pbLeft.redirectInput(ProcessBuilder.Redirect.INHERIT);
                pbLeft.redirectError(ProcessBuilder.Redirect.INHERIT);
                pbRight.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                pbRight.redirectError(ProcessBuilder.Redirect.INHERIT);

                List<ProcessBuilder> builders = List.of(pbLeft, pbRight);
                List<Process> pipelineProcesses = ProcessBuilder.startPipeline(builders);

                // For a 2-command pipeline, tracking the lifecycle depends on the rightmost command
                Process finalProcess = pipelineProcesses.get(pipelineProcesses.size() - 1);

                if (isBackground) {
                    int assignedJobId = 1;
                    if (!activeJobs.isEmpty()) {
                        int maxId = 0;
                        for (BackgroundJob job : activeJobs) {
                            if (job.id > maxId) maxId = job.id;
                        }
                        assignedJobId = maxId + 1;
                    }
                    originalOut.println("[" + assignedJobId + "] " + finalProcess.pid());
                    activeJobs.add(new BackgroundJob(assignedJobId, finalProcess, "Running", rawCommandString));
                } else {
                    // Wait for the final command in the pipeline to complete
                    finalProcess.waitFor();
                }
                continue;
            }

            // --- REDIRECTION HANDLING ---
            String redirectFile = null;
            int redirectIndex = -1;
            boolean isErrorRedirect = false; 
            boolean isAppend = false; 

            for (int i = 0; i < tokens.size(); i++) {
                String token = tokens.get(i);
                if (token.equals(">") || token.equals("1>")) {
                    if (i + 1 < tokens.size()) {
                        redirectFile = tokens.get(i + 1);
                        redirectIndex = i;
                        isErrorRedirect = false;
                        isAppend = false;
                        break;
                    }
                } else if (token.equals(">>") || token.equals("1>>")) {
                    if (i + 1 < tokens.size()) {
                        redirectFile = tokens.get(i + 1);
                        redirectIndex = i;
                        isErrorRedirect = false;
                        isAppend = true;
                        break;
                    }
                } else if (token.equals("2>")) {
                    if (i + 1 < tokens.size()) {
                        redirectFile = tokens.get(i + 1);
                        redirectIndex = i;
                        isErrorRedirect = true;
                        isAppend = false;
                        break;
                    }
                } else if (token.equals("2>>")) { 
                    if (i + 1 < tokens.size()) {
                        redirectFile = tokens.get(i + 1);
                        redirectIndex = i;
                        isErrorRedirect = true;
                        isAppend = true;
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

            // Set up redirection stream if requested
            PrintStream fileOut = null;
            if (redirectFile != null) {
                try {
                    File file = new File(redirectFile);
                    if (file.getParentFile() != null) {
                        file.getParentFile().mkdirs();
                    }
                    fileOut = new PrintStream(new FileOutputStream(file, isAppend)); 
                } catch (Exception e) {
                    originalErr.println("Shell error: Cannot write to file " + redirectFile);
                    continue;
                }
            }

            // Helper variables to easily direct output for builtins
            PrintStream outStream = (redirectFile != null && !isErrorRedirect) ? fileOut : originalOut;
            PrintStream errStream = (redirectFile != null && isErrorRedirect) ? fileOut : originalErr;

            // --- COMMAND ROUTING ---
            if (command.equals("exit")) {
                if (fileOut != null) fileOut.close();
                break;
            }

            else if (command.equals("echo")) {
                List<String> echoArgs = cmdTokens.subList(1, cmdTokens.size());
                String output = String.join(" ", echoArgs);
                outStream.println(output);
            }

            else if (command.equals("pwd")) {
                String output = System.getProperty("user.dir");
                outStream.println(output);
            }

            else if (command.equals("jobs")) {
                // --- BUILTIN REAPING POINT ---
                // Print both Running and Done jobs, then clear Done items
                reapCompletedJobs(outStream, false);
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
                        errStream.println("cd: " + originalTarget + ": No such file or directory");
                    }
                } catch (Exception e) {
                    errStream.println("cd: " + originalTarget + ": No such file or directory");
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
                    || targetCmd.equals("cd")
                    || targetCmd.equals("jobs")) { 
                    output = targetCmd + " is a shell builtin";
                } else {
                    String fullPath = findInPath(targetCmd);
                    if (fullPath != null) {
                        output = targetCmd + " is " + fullPath;
                    } else {
                        output = targetCmd + ": not found";
                    }
                }
                outStream.println(output);
            }

            else {
                // External System Binaries (e.g., cat, ls, sleep)
                String fullPath = findInPath(command);

                if (fullPath != null) {
                    if (command.contains(" ") || command.contains(File.separator)) {
                        cmdTokens.set(0, fullPath);
                    }

                    ProcessBuilder pb = new ProcessBuilder(cmdTokens);
                    pb.directory(new File(System.getProperty("user.dir")));
                    
                    if (redirectFile != null) {
                        File targetFile = new File(redirectFile);
                        if (isErrorRedirect) {
                            if (isAppend) {
                                pb.redirectError(ProcessBuilder.Redirect.appendTo(targetFile));
                            } else {
                                pb.redirectError(targetFile);
                            }
                            pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                        } else {
                            if (isAppend) {
                                pb.redirectOutput(ProcessBuilder.Redirect.appendTo(targetFile));
                            } else {
                                pb.redirectOutput(targetFile);
                            }
                            pb.redirectError(ProcessBuilder.Redirect.INHERIT);
                        }
                        pb.redirectInput(ProcessBuilder.Redirect.INHERIT);
                    } else {
                        pb.inheritIO();
                    }
                    
                    Process process = pb.start();
                    
                    if (isBackground) {
                        // --- DYNAMIC RECYCLING CALCULATION ---
                        int assignedJobId = 1;
                        if (!activeJobs.isEmpty()) {
                            int maxId = 0;
                            for (BackgroundJob job : activeJobs) {
                                if (job.id > maxId) {
                                    maxId = job.id;
                                }
                            }
                            assignedJobId = maxId + 1;
                        }

                        // Print background tracking initialization metadata information
                        originalOut.println("[" + assignedJobId + "] " + process.pid());
                        
                        // Register background metadata globally with child process entity
                        activeJobs.add(new BackgroundJob(assignedJobId, process, "Running", rawCommandString));
                    } else {
                        process.waitFor();
                    }
                } else {
                    errStream.println(command + ": command not found");
                }
            }

            // Cleanup stream assets for the next cycle loop
            if (fileOut != null) {
                fileOut.close();
            }
        }
    }

    /**
     * Reaps background processes, handles formatting states, and clears terminated instances.
     * @param outStream    The target output stream to print to.
     * @param showOnlyDone If true, prints only jobs that just transitioned to "Done". 
     * If false, prints all current statuses (Both Running and Done).
     */
    private static void reapCompletedJobs(PrintStream outStream, boolean showOnlyDone) {
        int totalJobs = activeJobs.size();
        List<BackgroundJob> jobsToRemove = new ArrayList<>();

        for (int i = 0; i < totalJobs; i++) {
            BackgroundJob job = activeJobs.get(i);
            
            // Allow a tiny 15ms window for OS asynchronous process structures to update cleanly
            boolean alive = job.process.isAlive();
            if (alive) {
                try {
                    alive = !job.process.waitFor(15, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    alive = job.process.isAlive();
                }
            }

            if (!alive) {
                job.status = "Done";
            }

            // Skip printing running jobs if we're only performing automatic prompt reaping
            if (showOnlyDone && job.status.equals("Running")) {
                continue;
            }

            // Calculate current markers dynamically based on the active state view index
            char marker = ' '; 
            if (i == totalJobs - 1) {
                marker = '+'; 
            } else if (i == totalJobs - 2) {
                marker = '-'; 
            }

            String displayCommand = job.commandString;
            if (job.status.equals("Done")) {
                if (displayCommand.endsWith("&")) {
                    displayCommand = displayCommand.substring(0, displayCommand.lastIndexOf('&')).trim();
                }
                jobsToRemove.add(job);
            }

            // Print the job status row matching precise specifications
            outStream.printf("[%d]%c  %-24s%s\n", job.id, marker, job.status, displayCommand);
        }

        // Clean out tracked jobs that have completed execution
        activeJobs.removeAll(jobsToRemove);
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