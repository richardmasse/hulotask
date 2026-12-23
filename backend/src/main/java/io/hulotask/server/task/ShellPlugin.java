package io.hulotask.server.task;

import io.hulotask.server.workflow.DefinitionException;
import io.hulotask.server.workflow.Flow;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;

@Component
public class ShellPlugin implements TaskPlugin {
    private static final boolean WINDOWS = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
    private static final int MAX_OUTPUT = 90000;
    private static final List<String> COMMON_VARIABLES = List.of("PATH", "SystemRoot", "ComSpec", "TEMP", "TMP", "LANG");
    /** Locations that Windows tools need (ssh reads its keys and configuration from the profile and ProgramData). */
    private static final List<String> WINDOWS_VARIABLES = List.of("PATHEXT", "SystemDrive", "windir", "USERPROFILE", "USERNAME",
            "HOMEDRIVE", "HOMEPATH", "APPDATA", "LOCALAPPDATA", "ProgramData", "ProgramFiles", "ProgramFiles(x86)");

    /** Locations and locale that Unix tools need (git, curl and ssh look for their configuration in HOME). */
    private static final List<String> UNIX_VARIABLES = List.of("HOME", "USER", "LOGNAME", "SHELL", "TMPDIR", "TZ", "LC_ALL", "LC_CTYPE");

    @Override public String type() { return "shell"; }
    @Override public String label() { return "Shell"; }
    @Override public String description() {
        return "Runs a command in the built-in agent. Inputs are exposed as HULOTASK_INPUT_<NAME> environment variables.";
    }
    @Override public Map<String, Object> schema() {
        return Map.of("type", "object", "required", List.of("command"), "properties", Map.of(
                "command", Map.of("type", "string", "title", "Commande", "x-widget", "code",
                        "description", WINDOWS ? "Exécutée par cmd.exe /c" : "Exécutée par /bin/sh -c")));
    }
    @Override public void validate(Flow.Task task) {
        if (task.command() == null || task.command().isBlank()) throw new DefinitionException(task.id(), "Shell task requires command");
    }

    /**
     * Only an allowlist is inherited, so that the server's secrets never reach a task. Windows variable names are
     * case-insensitive ("Path" is the usual spelling of PATH there), unlike the keys of ProcessBuilder.environment().
     */
    static Map<String, String> allowedEnvironment(Map<String, String> inherited, boolean windows) {
        Map<String, String> source = inherited;
        List<String> names = new ArrayList<>(COMMON_VARIABLES);
        if (windows) {
            source = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            source.putAll(inherited);
            names.addAll(WINDOWS_VARIABLES);
        } else {
            names.addAll(UNIX_VARIABLES);
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (String name : names) if (source.containsKey(name)) result.put(name, source.get(name));
        return result;
    }

    @Override
    public Result execute(Flow.Task task, Map<String, String> inputs, Consumer<String> log) throws Exception {
        Path directory = Files.createTempDirectory("hulotask-task-");
        Process process = null;
        try {
            ProcessBuilder builder = WINDOWS ? new ProcessBuilder("cmd.exe", "/c", task.command())
                                             : new ProcessBuilder("/bin/sh", "-c", task.command());
            builder.directory(directory.toFile()).redirectErrorStream(true);
            Map<String, String> allowed = allowedEnvironment(builder.environment(), WINDOWS);
            builder.environment().clear();
            builder.environment().putAll(allowed);
            inputs.forEach((key, value) -> builder.environment().put("HULOTASK_INPUT_" + key.toUpperCase(Locale.ROOT).replace('-', '_'), value));
            process = builder.start();
            process.getOutputStream().close(); // no interactive input: tools such as ssh must not wait on stdin
            Process active = process;
            StringBuilder output = new StringBuilder();
            CompletableFuture<Void> reader = CompletableFuture.runAsync(() -> {
                try (Reader stream = new InputStreamReader(active.getInputStream(), StandardCharsets.UTF_8)) {
                    char[] buffer = new char[4096];
                    int count;
                    while ((count = stream.read(buffer)) != -1) {
                        String chunk = new String(buffer, 0, count);
                        if (output.length() < MAX_OUTPUT) output.append(chunk, 0, Math.min(chunk.length(), MAX_OUTPUT - output.length()));
                        log.accept(chunk);
                    }
                } catch (IOException ignored) { }
            }, Executors.newVirtualThreadPerTaskExecutor());
            if (!process.waitFor(task.timeout(), TimeUnit.SECONDS)) throw new TimeoutException("Task exceeded " + task.timeout() + " seconds");
            reader.get(5, TimeUnit.SECONDS);
            return new Result(process.exitValue(), output.toString());
        } finally {
            if (process != null) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
            try (var paths = Files.walk(directory)) {
                paths.sorted(Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (IOException ignored) { } });
            }
        }
    }
}
