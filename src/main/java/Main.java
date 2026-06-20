import java.io.File;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.FileOutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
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
            reapCompletedJobs(originalOut, true);

            originalOut.print("$ ");
            String input = scanner.nextLine().trim();

            if (input.isEmpty()) {
                continue;
            }

            String rawCommandString = input;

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

            // Handle dual pipeline processing configurations dynamically
            if (pipeIndex != -1) {
                List<String> leftCmdTokens = new ArrayList<>(tokens.subList(0, pipeIndex));
                List<String> rightCmdTokens = new ArrayList<>(tokens.subList(pipeIndex + 1, tokens.size()));

                if (leftCmdTokens.isEmpty() || rightCmdTokens.isEmpty()) {
                    originalErr.println("Shell error: Invalid pipeline configuration");
                    continue;
                }

                // Create a memory bridge pipe coupling left command stdout to right command stdin
                PipedOutputStream pipeOut = new PipedOutputStream();
                PipedInputStream pipeIn = new PipedInputStream(pipeOut);
                PrintStream leftOutStream = new PrintStream(pipeOut, true);

                // Execute Left Side asynchronously or synchronously depending on context
                Thread leftThread = new Thread(() -> {
                    try {
                        executeSingleCommand(leftCmdTokens, System.in, leftOutStream, originalErr);
                    } catch (Exception e) {
                        // Suppress execution bugs safely inside the branch thread
                    } finally {
                        leftOutStream.close();
                    }
                });

                leftThread.start();

                // Execute Right Side on the main process thread, pulling from the pipe buffer
                executeSingleCommand(rightCmdTokens, pipeIn, originalOut, originalErr);

                // Await pipeline finalization sequence safely
                leftThread.join();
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

            List<String> cmdTokens = tokens;
            if (redirectIndex != -1) {
                cmdTokens = new ArrayList<>(tokens.subList(0, redirectIndex));
            }

            if (cmdTokens.isEmpty()) {
                continue;
            }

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

            PrintStream outStream = (redirectFile != null && !isErrorRedirect) ? fileOut : originalOut;
            PrintStream errStream = (redirectFile != null && isErrorRedirect) ? fileOut : originalErr;

            // Handle execution metadata for standard background processes
            if (isBackground && !isBuiltin(cmdTokens.get(0))) {
                String command = cmdTokens.get(0);
                String fullPath = findInPath(command);
                if (fullPath != null) {
                    cmdTokens.set(0, fullPath);
                    ProcessBuilder pb = new ProcessBuilder(cmdTokens);
                    pb.directory(new File(System.getProperty("user.dir")));
                    pb.inheritIO();
                    Process process = pb.start();

                    int assignedJobId = 1;
                    if (!activeJobs.isEmpty()) {
                        int maxId = 0;
                        for (BackgroundJob job : activeJobs) {
                            if (job.id > maxId) maxId = job.id;
                        }
                        assignedJobId = maxId + 1;
                    }
                    originalOut.println("[" + assignedJobId + "] " + process.pid());
                    activeJobs.add(new BackgroundJob(assignedJobId, process, "Running", rawCommandString));
                } else {
                    errStream.println(command + ": command not found");
                }
            } else {
                executeSingleCommand(cmdTokens, System.in, outStream, errStream);
            }

            if (fileOut != null) {
                fileOut.close();
            }
        }
    }

    /**
     * Determines whether a given target command maps to an internal shell builtin.
     */
    private static boolean isBuiltin(String command) {
        return command.equals("echo") || command.equals("exit") || command.equals("type") 
            || command.equals("pwd") || command.equals("cd") || command.equals("jobs");
    }

    /**
     * Dispatches execution routines, adapting flexibly to both built-ins and external paths.
     */
    private static void executeSingleCommand(List<String> cmdTokens, InputStream inStream, PrintStream outStream, PrintStream errStream) throws Exception {
        String command = cmdTokens.get(0);

        if (command.equals("exit")) {
            System.exit(0);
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
            reapCompletedJobs(outStream, false);
        }

        else if (command.equals("cd")) {
            if (cmdTokens.size() < 2) return;
            String targetPath = cmdTokens.get(1);
            String originalTarget = targetPath;

            if (targetPath.equals("~")) {
                targetPath = System.getenv("HOME");
            }

            File currentDir = new File(System.getProperty("user.dir"));
            File destination = new File(targetPath).isAbsolute() ? new File(targetPath) : new File(currentDir, targetPath);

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
            if (cmdTokens.size() < 2) return;
            String targetCmd = cmdTokens.get(1);
            String output;

            if (isBuiltin(targetCmd)) { 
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
            // External System Binaries execution module
            String fullPath = findInPath(command);
            if (fullPath != null) {
                cmdTokens.set(0, fullPath);
                ProcessBuilder pb = new ProcessBuilder(cmdTokens);
                pb.directory(new File(System.getProperty("user.dir")));

                // Direct streams contextually based on execution workflow
                if (inStream == System.in) pb.redirectInput(ProcessBuilder.Redirect.INHERIT);
                if (outStream == System.out) pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                if (errStream == System.err) pb.redirectError(ProcessBuilder.Redirect.INHERIT);

                Process process = pb.start();

                // Manually pipe dynamic runtime buffers if redirected via standard primitives
                if (inStream != System.in) {
                    inStream.transferTo(process.getOutputStream());
                    process.getOutputStream().close();
                }

                if (outStream != System.out) {
                    process.getInputStream().transferTo(outStream);
                }
                if (errStream != System.err) {
                    process.getErrorStream().transferTo(errStream);
                }

                process.waitFor();
            } else {
                errStream.println(command + ": command not found");
            }
        }
    }

    private static void reapCompletedJobs(PrintStream outStream, boolean showOnlyDone) {
        int totalJobs = activeJobs.size();
        List<BackgroundJob> jobsToRemove = new ArrayList<>();

        for (int i = 0; i < totalJobs; i++) {
            BackgroundJob job = activeJobs.get(i);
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

            if (showOnlyDone && job.status.equals("Running")) {
                continue;
            }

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

            outStream.printf("[%d]%c  %-24s%s\n", job.id, marker, job.status, displayCommand);
        }
        activeJobs.removeAll(jobsToRemove);
    }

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