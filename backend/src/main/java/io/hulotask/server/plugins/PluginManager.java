package io.hulotask.server.plugins;

import io.hulotask.plugin.HulotaskPlugin;
import io.hulotask.server.security.Secrets;
import io.hulotask.server.task.TaskPlugin;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Task types installed as jars in {@code hulotask.plugins.directory}. Each server instance loads its own
 * directory. A broken jar is reported and never prevents the server or the other plugins from starting.
 */
@Component
public class PluginManager implements DisposableBean {
    private static final Logger log = LoggerFactory.getLogger(PluginManager.class);
    private static final String FILE = "[A-Za-z0-9][A-Za-z0-9._-]{0,119}\\.jar";
    private static final String TYPE = "[a-z][a-z0-9-]{1,39}";
    private static final Pattern VARIABLE = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)}");

    public record Type(String type, String label, String description) {}
    /** An installed file: its task types, or the reason why it is not usable. */
    public record Installed(String file, String version, long size, List<Type> types, String error) {}
    private record State(Map<String, TaskPlugin> plugins, List<PluginJar> jars, List<Installed> files) {}

    private final Path directory;
    private final boolean uploadEnabled;
    private final Secrets secrets;
    private final Set<String> reserved = new HashSet<>(Set.of("subflow", "job"));
    private volatile State state = new State(Map.of(), List.of(), List.of());

    public PluginManager(@Value("${hulotask.plugins.directory:./plugins}") String directory,
                         @Value("${hulotask.plugins.upload-enabled:false}") boolean uploadEnabled, Secrets secrets) {
        this.secrets = secrets;
        this.directory = Path.of(directory).toAbsolutePath().normalize();
        this.uploadEnabled = uploadEnabled;
    }

    /** Called once with the built-in types, which plugins cannot replace; then loads the directory. */
    public synchronized void start(Collection<String> builtin) {
        reserved.addAll(builtin);
        reload();
    }

    public Map<String, TaskPlugin> plugins() { return state.plugins(); }
    public List<Installed> installed() { return state.files(); }
    public Path directory() { return directory; }
    public boolean uploadEnabled() { return uploadEnabled; }

    /** Reads the directory again: new, replaced and deleted jars, and settings. Running tasks finish with the previous version. */
    public synchronized void reload() {
        Map<String, TaskPlugin> plugins = new LinkedHashMap<>();
        List<PluginJar> jars = new ArrayList<>();
        List<Installed> files = new ArrayList<>();
        for (Path file : jarFiles()) {
            String name = file.getFileName().toString();
            PluginJar jar = null;
            try {
                jar = new PluginJar(file);
                List<PluginTask> tasks = tasks(jar, plugins.keySet());
                for (int i = 0; i < tasks.size(); i++) {
                    HulotaskPlugin plugin = jar.plugins.get(i);
                    Map<String, String> settings = settings(tasks.get(i).type());
                    jar.inLoader(() -> { plugin.configure(settings); return null; });
                }
                tasks.forEach(task -> plugins.put(task.type(), task));
                jars.add(jar);
                files.add(new Installed(name, jar.version(), size(file), types(tasks), null));
                log.info("Plugin {} loaded: {}", name, tasks.stream().map(PluginTask::type).toList());
            } catch (Exception e) {
                if (jar != null) jar.retire();
                log.warn("Plugin {} could not be loaded", name, e);
                files.add(new Installed(name, null, size(file), List.of(), message(e)));
            }
        }
        State previous = state;
        state = new State(Collections.unmodifiableMap(plugins), jars, List.copyOf(files));
        previous.jars().forEach(PluginJar::retire);
    }

    /** Installs or replaces a jar, after checking that it loads and does not redefine another file's types. */
    public synchronized void install(String name, InputStream content) throws IOException {
        requireUpload();
        checkName(name);
        Path candidate = Files.createTempFile("hulotask-upload-", ".jar");
        try {
            Files.copy(content, candidate, StandardCopyOption.REPLACE_EXISTING);
            Set<String> taken = new HashSet<>();
            state.files().stream().filter(f -> !f.file().equals(name)).forEach(f -> f.types().forEach(t -> taken.add(t.type())));
            PluginJar jar = null;
            try {
                jar = new PluginJar(candidate);
                tasks(jar, taken);
            } catch (Exception e) {
                throw new IllegalArgumentException("Invalid plugin: " + message(e));
            } finally {
                if (jar != null) jar.retire();
            }
            try {
                Files.createDirectories(directory);
                Files.copy(candidate, directory.resolve(name), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                throw notWritable(e);
            }
        } finally {
            Files.deleteIfExists(candidate);
        }
        reload();
    }

    public synchronized void uninstall(String name) {
        requireUpload();
        checkName(name);
        try {
            if (!Files.deleteIfExists(directory.resolve(name))) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Plugin not found");
        } catch (IOException e) {
            throw notWritable(e);
        }
        reload();
    }

    @Override public void destroy() { state.jars().forEach(PluginJar::retire); }

    private void requireUpload() {
        if (!uploadEnabled)
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Installing plugins from the console is disabled on this server (HULOTASK_PLUGINS_UPLOAD)");
    }

    private ResponseStatusException notWritable(IOException e) {
        return new ResponseStatusException(HttpStatus.CONFLICT, "The plugins directory is not writable: " + directory, e);
    }

    private static void checkName(String name) {
        if (name == null || !name.matches(FILE))
            throw new IllegalArgumentException("The plugin must be a .jar file named with letters, digits, dots, underscores or hyphens");
    }

    private List<Path> jarFiles() {
        if (!Files.isDirectory(directory)) return List.of();
        try (Stream<Path> files = Files.list(directory)) {
            return files.filter(f -> Files.isRegularFile(f) && f.getFileName().toString().matches(FILE)).sorted().toList();
        } catch (IOException e) {
            log.warn("Plugins directory {} cannot be read", directory, e);
            return List.of();
        }
    }

    private List<PluginTask> tasks(PluginJar jar, Set<String> taken) throws Exception {
        List<PluginTask> tasks = new ArrayList<>();
        Set<String> seen = new HashSet<>(taken);
        for (HulotaskPlugin plugin : jar.plugins) {
            PluginTask task = jar.inLoader(() -> new PluginTask(plugin, jar, secrets));
            if (task.type() == null || !task.type().matches(TYPE)) throw new IllegalArgumentException("Invalid task type: " + task.type());
            if (reserved.contains(task.type()) || !seen.add(task.type())) throw new IllegalArgumentException("Task type already defined: " + task.type());
            tasks.add(task);
        }
        return tasks;
    }

    private static List<Type> types(List<PluginTask> tasks) {
        return tasks.stream().map(t -> new Type(t.type(), t.label(), t.description())).toList();
    }

    /** Reads {@code <type>.properties}; {@code ${NAME}} is replaced with an environment variable. */
    private Map<String, String> settings(String type) throws IOException {
        Path file = directory.resolve(type + ".properties");
        if (!Files.isRegularFile(file)) return Map.of();
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) { properties.load(reader); }
        Map<String, String> result = new TreeMap<>();
        for (String key : properties.stringPropertyNames()) result.put(key, resolve(properties.getProperty(key), System.getenv()));
        return Collections.unmodifiableMap(result);
    }

    static String resolve(String value, Map<String, String> environment) {
        return VARIABLE.matcher(value).replaceAll(match -> {
            String found = environment.get(match.group(1));
            if (found == null) throw new IllegalArgumentException("Environment variable " + match.group(1) + " is not set");
            return Matcher.quoteReplacement(found);
        });
    }

    private static long size(Path file) { try { return Files.size(file); } catch (IOException e) { return 0; } }
    private static String message(Exception e) { return e.getMessage() == null ? e.toString() : e.getMessage(); }
}
