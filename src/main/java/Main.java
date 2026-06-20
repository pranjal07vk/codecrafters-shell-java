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
    private static class BackgroundJob {
        int id;
        Process process; 
        String status;
        String commandString;

        BackgroundJob(int id, Process process, String status, String commandString) {
            this.id = id;
            this.process = process;
            this.status = status;
            this.commandString = commandString;
        }
    }

    private static final List<BackgroundJob> activeJobs = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        Scanner scanner = new Scanner(System.in);
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;

        while (true) {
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

            boolean isBackground = false;
            if (tokens.get(tokens.size() - 1).equals("&")) {
                isBackground = true;
                tokens.remove(tokens.size() - 1);
            }

            if (tokens.isEmpty()) {
                continue;
            }

            // --- MULTI-STAGE PIPELINE DETECTOR ---
            boolean hasPipe = false;
            List<List<String>> pipelineCommands = new ArrayList<>();
            List<String> currentCmdTokens = new ArrayList<>();

            for (String token : tokens) {
                if (token.equals("|")) {
                    hasPipe = true;
                    if (!currentCmdTokens.isEmpty()) {
                        pipelineCommands.add(currentCmdTokens);
                        currentCmdTokens = new ArrayList<>();
                    }
                } else {
                    currentCmdTokens.add(token);
                }
            }
            if (!currentCmdTokens.isEmpty()) {
                pipelineCommands.add(currentCmdTokens);
            }

            if (hasPipe) {
                if (pipelineCommands.isEmpty() || pipelineCommands.size() < 2) {
                    originalErr.println("Shell error: Invalid pipeline configuration");
                    continue;
                }

                // Check if any command in the chain is a shell builtin
                boolean absoluteExternalPipeline = true;
                for (List<String> cmd : pipelineCommands) {
                    if (isBuiltin(cmd.get(0))) {
                        absoluteExternalPipeline = false;
                        break;
                    }
                }

                if (absoluteExternalPipeline) {
                    // Pure External Multi-Stage Pipeline (Native OS Optimization)
                    List<ProcessBuilder> builders = new ArrayList<>();
                    boolean errorFound = false;

                    for (int i = 0; i < pipelineCommands.size(); i++) {
                        List<String> cmdTokens = pipelineCommands.get(i);
                        String command = cmdTokens.get(0);
                        String fullPath = findInPath(command);

                        if (fullPath == null) {
                            originalErr.println(command + ": command not found");
                            errorFound = true;
                            break;
                        }

                        if (command.contains(File.separator)) {
                            cmdTokens.set(0, fullPath);
                        }

                        ProcessBuilder pb = new ProcessBuilder(cmdTokens);
                        pb.directory(new File(System.getProperty("user.dir")));

                        // Connect endpoints to console environment
                        if (i == 0) pb.redirectInput(ProcessBuilder.Redirect.INHERIT);
                        if (i == pipelineCommands.size() - 1) pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                        pb.redirectError(ProcessBuilder.Redirect.INHERIT);

                        builders.add(pb);
                    }

                    if (errorFound) continue;

                    List<Process> pipeline = ProcessBuilder.startPipeline(builders);
                    // Wait for the final command in the chain to complete execution
                    pipeline.get(pipeline.size() - 1).waitFor();

                } else {
                    // Hybrid Pipeline Route (Involving Shell Built-ins)
                    InputStream currentIn = System.in;
                    List<Thread> pipelineThreads = new ArrayList<>();
                    
                    for (int i = 0; i < pipelineCommands.size(); i++) {
                        List<String> cmdTokens = pipelineCommands.get(i);
                        boolean isLast = (i == pipelineCommands.size() - 1);
                        
                        InputStream stepIn = currentIn;
                        PrintStream stepOut;
                        PipedOutputStream nextPipeOut = null;

                        if (!isLast) {
                            nextPipeOut = new PipedOutputStream();
                            PipedInputStream nextPipeIn = new PipedInputStream(nextPipeOut);
                            stepOut = new PrintStream(nextPipeOut, true);
                            currentIn = nextPipeIn; // Route input for next command stage
                        } else {
                            stepOut = originalOut;
                        }

                        final PrintStream finalStepOut = stepOut;
                        Thread stepThread = new Thread(() -> {
                            try {
                                executeSingleCommand(cmdTokens, stepIn, finalStepOut, originalErr);
                            } catch (Exception e) {
                            } finally {
                                if (!isLast) finalStepOut.close();
                            }
                        });

                        pipelineThreads.add(stepThread);
                        stepThread.start();
                    }

                    // Await full multi-stage lifecycle finalization sequence
                    for (Thread thread : pipelineThreads) {
                        thread.join();
                    }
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
                        redirectFile = tokens.get(i + 1); redirectIndex = i; isErrorRedirect = false; isAppend = false; break;
                    }
                } else if (token.equals(">>") || token.equals("1>>")) {
                    if (i + 1 < tokens.size()) {
                        redirectFile = tokens.get(i + 1); redirectIndex = i; isErrorRedirect = false; isAppend = true; break;
                    }
                } else if (token.equals("2>")) {
                    if (i + 1 < tokens.size()) {
                        redirectFile = tokens.get(i + 1); redirectIndex = i; isErrorRedirect = true; isAppend = false; break;
                    }
                } else if (token.equals("2>>")) { 
                    if (i + 1 < tokens.size()) {
                        redirectFile = tokens.get(i + 1); redirectIndex = i; isErrorRedirect = true; isAppend = true; break;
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
                    if (file.getParentFile() != null) file.getParentFile().mkdirs();
                    fileOut = new PrintStream(new FileOutputStream(file, isAppend)); 
                } catch (Exception e) {
                    originalErr.println("Shell error: Cannot write to file " + redirectFile);
                    continue;
                }
            }

            PrintStream outStream = (redirectFile != null && !isErrorRedirect) ? fileOut : originalOut;
            PrintStream errStream = (redirectFile != null && isErrorRedirect) ? fileOut : originalErr;

            if (isBackground && !isBuiltin(cmdTokens.get(0))) {
                String command = cmdTokens.get(0);
                String fullPath = findInPath(command);
                if (fullPath != null) {
                    if (command.contains(File.separator)) {
                        cmdTokens.set(0, fullPath);
                    }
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

            if (fileOut != null) fileOut.close();
        }
    }

    private static boolean isBuiltin(String command) {
        return command.equals("echo") || command.equals("exit") || command.equals("type") 
            || command.equals("pwd") || command.equals("cd") || command.equals("jobs");
    }

    private static void executeSingleCommand(List<String> cmdTokens, InputStream inStream, PrintStream outStream, PrintStream errStream) throws Exception {
        String command = cmdTokens.get(0);

        if (command.equals("exit")) {
            System.exit(0);
        } else if (command.equals("echo")) {
            List<String> echoArgs = cmdTokens.subList(1, cmdTokens.size());
            outStream.println(String.join(" ", echoArgs));
        } else if (command.equals("pwd")) {
            outStream.println(System.getProperty("user.dir"));
        } else if (command.equals("jobs")) {
            reapCompletedJobs(outStream, false);
        } else if (command.equals("cd")) {
            if (cmdTokens.size() < 2) return;
            String targetPath = cmdTokens.get(1);
            if (targetPath.equals("~")) targetPath = System.getenv("HOME");

            File currentDir = new File(System.getProperty("user.dir"));
            File destination = new File(targetPath).isAbsolute() ? new File(targetPath) : new File(currentDir, targetPath);

            try {
                destination = destination.getCanonicalFile();
                if (destination.exists() && destination.isDirectory()) {
                    System.setProperty("user.dir", destination.getAbsolutePath());
                } else {
                    errStream.println("cd: " + cmdTokens.get(1) + ": No such file or directory");
                }
            } catch (Exception e) {
                errStream.println("cd: " + cmdTokens.get(1) + ": No such file or directory");
            }
        } else if (command.equals("type")) {
            if (cmdTokens.size() < 2) return;
            String targetCmd = cmdTokens.get(1);
            if (isBuiltin(targetCmd)) { 
                outStream.println(targetCmd + " is a shell builtin");
            } else {
                String fullPath = findInPath(targetCmd);
                outStream.println(fullPath != null ? targetCmd + " is " + fullPath : targetCmd + ": not found");
            }
        } else {
            String fullPath = findInPath(command);
            if (fullPath != null) {
                List<String> exactArgs = new ArrayList<>(cmdTokens);
                if (command.contains(File.separator)) {
                    exactArgs.set(0, fullPath);
                }

                ProcessBuilder pb = new ProcessBuilder(exactArgs);
                pb.directory(new File(System.getProperty("user.dir")));

                if (inStream == System.in) pb.redirectInput(ProcessBuilder.Redirect.INHERIT);
                if (outStream == System.out) pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                if (errStream == System.err) pb.redirectError(ProcessBuilder.Redirect.INHERIT);

                Process process = pb.start();

                if (inStream != System.in) {
                    Thread pumpInput = new Thread(() -> {
                        try {
                            byte[] buffer = new byte[4096];
                            int read;
                            while ((read = inStream.read(buffer)) != -1) {
                                process.getOutputStream().write(buffer, 0, read);
                                process.getOutputStream().flush();
                            }
                        } catch (Exception e) {}
                        try { process.getOutputStream().close(); } catch (Exception e) {}
                    });
                    pumpInput.start();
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

            if (!alive) job.status = "Done";
            if (showOnlyDone && job.status.equals("Running")) continue;

            char marker = (i == totalJobs - 1) ? '+' : ((i == totalJobs - 2) ? '-' : ' ');
            String displayCommand = job.commandString;
            if (job.status.equals("Done")) {
                if (displayCommand.endsWith("&")) displayCommand = displayCommand.substring(0, displayCommand.lastIndexOf('&')).trim();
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
                    if (i + 1 < input.length()) { i++; currentToken.append(input.charAt(i)); contentAdded = true; }
                } else if (c == '\'' || c == '"') {
                    currentQuote = c; contentAdded = true; 
                } else if (c == ' ') {
                    if (contentAdded || currentToken.length() > 0) { tokens.add(currentToken.toString()); currentToken.setLength(0); contentAdded = false; }
                } else {
                    currentToken.append(c); contentAdded = true;
                }
            } else {
                if (c == currentQuote) {
                    currentQuote = '\0'; 
                } else if (currentQuote == '"' && c == '\\') {
                    if (i + 1 < input.length()) {
                        char nextChar = input.charAt(i + 1);
                        if (nextChar == '"' || nextChar == '\\' || nextChar == '$' || nextChar == '`') { i++; currentToken.append(nextChar); }
                        else { currentToken.append(c); }
                    } else { currentToken.append(c); }
                } else {
                    currentToken.append(c);
                }
            }
        }
        if (contentAdded || currentToken.length() > 0) tokens.add(currentToken.toString());
        return tokens;
    }

    private static String findInPath(String command) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null) return null;
        for (String dir : pathEnv.split(File.pathSeparator)) {
            File file = new File(dir, command);
            if (file.exists() && file.isFile() && file.canExecute()) return file.getAbsolutePath();
        }
        return null;
    }
}