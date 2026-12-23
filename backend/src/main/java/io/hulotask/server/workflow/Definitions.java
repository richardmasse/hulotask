package io.hulotask.server.workflow;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator;
import io.hulotask.server.agent.JobDefinition;
import io.hulotask.server.agent.JobDefinitionRepository;
import io.hulotask.server.namespace.Namespaces;
import io.hulotask.server.plugins.PluginManager;
import io.hulotask.server.security.Secrets;
import io.hulotask.server.task.TaskPlugin;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.nodes.*;

/**
 * Parses, validates and resolves workflow definitions.
 *
 * <p>{@link #parse} validates a definition written by a user and resolves references and job
 * defaults. {@link #compile} reads an already validated snapshot and is cached by content hash, so the
 * engine never re-parses YAML on its hot paths.</p>
 */
@Component
public class Definitions {
    public static final String ID = "[a-zA-Z0-9_-]{1,80}";
    private static final int CACHE_SIZE = 2000;

    private final ObjectMapper yaml = new ObjectMapper(new YAMLFactory().disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER));
    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, TaskPlugin> plugins = new LinkedHashMap<>();
    private final JobDefinitionRepository jobs;
    private final Map<String, Flow> compiled = new ConcurrentHashMap<>();
    private final Namespaces namespaces;
    private final PluginManager installed;
    private final Secrets secrets;

    public Definitions(List<TaskPlugin> plugins, JobDefinitionRepository jobs, Namespaces namespaces, PluginManager installed, Secrets secrets) {
        this.secrets = secrets;
        this.jobs = jobs;
        this.namespaces = namespaces;
        this.installed = installed;
        plugins.forEach(p -> this.plugins.put(p.type(), p));
        installed.start(this.plugins.keySet());
    }

    /** Built-in task types, then installed ones. */
    public Map<String, TaskPlugin> plugins() {
        Map<String, TaskPlugin> all = new LinkedHashMap<>(plugins);
        installed.plugins().forEach(all::putIfAbsent);
        return Collections.unmodifiableMap(all);
    }

    public Set<String> types() {
        Set<String> types = new LinkedHashSet<>(plugins().keySet());
        types.add("subflow");
        types.add("job");
        return types;
    }

    public Flow parse(String source) {
        try {
            if (source == null || source.length() > 200000) throw new IllegalArgumentException("YAML is required and limited to 200 KB");
            Flow flow = yaml.readValue(source, Flow.class);
            if (flow == null || flow.id() == null) throw new IllegalArgumentException("The workflow needs a name with at least one letter or digit");
            if (!flow.id().matches(ID))
                throw new IllegalArgumentException("Flow id must contain 1–80 letters, digits, underscores or hyphens");
            if (flow.tasks() == null || flow.tasks().isEmpty() || flow.tasks().size() > 200)
                throw new IllegalArgumentException("Define between 1 and 200 tasks");
            String namespace = flow.ns();
            namespaces.require(namespace);
            if (flow.scheduleIds() != null && flow.scheduleIds().stream().anyMatch(id -> id == null || !id.matches(ID)))
                throw new IllegalArgumentException("Schedule ids must be valid ids, without a namespace: schedules are shared by every namespace");
            flow = new Flow(flow.id(), flow.name(), flow.description(), flow.inputs(), flow.cron(), flow.concurrency(), flow.workerGroup(),
                    flow.eventWindowStart(), flow.eventWindowEnd(), flow.tasks().stream().map(t -> resolve(t, namespace)).toList(), flow.scheduleIds(),
                    Namespaces.DEFAULT.equals(namespace) ? null : namespace);
            validateFlow(flow);
            return flow;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (UnrecognizedPropertyException e) {
            throw new IllegalArgumentException("taskRef".equals(e.getPropertyName())
                    ? "taskRef: the task library no longer exists, configure the task in the workflow" : "Invalid YAML: " + e.getMessage());
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid YAML: " + e.getMessage());
        }
    }

    private static void checkLabels(String taskId, String name, String description) {
        if (name != null && (name.isBlank() || name.length() > Flow.MAX_NAME)) throw new DefinitionException(taskId, "Name: 1–" + Flow.MAX_NAME + " characters");
        if (description != null && description.length() > Flow.MAX_DESCRIPTION)
            throw new DefinitionException(taskId, "Description: " + Flow.MAX_DESCRIPTION + " characters maximum");
    }

    /**
     * Writes the derived id into a definition that only has a name. The id of a saved definition is thus
     * fixed: renaming it later keeps its history, its rights and the references to it.
     */
    public String withId(String source, String id) {
        try {
            JsonNode tree = yaml.readTree(source);
            if (tree.hasNonNull("id")) return source;
            ObjectNode expected = yaml.createObjectNode().put("id", id);
            tree.fields().forEachRemaining(field -> { if (!field.getKey().equals("id")) expected.set(field.getKey(), field.getValue()); });
            String prefixed = "id: \"" + id + "\"\n" + source; // keeps the author's comments and layout
            try { if (!tree.has("id") && yaml.readTree(prefixed).equals(expected)) return prefixed; } catch (Exception flowStyle) { /* rewritten below */ }
            return yaml.writeValueAsString(expected);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid YAML: " + e.getMessage());
        }
    }

    /**
     * Encrypts the passwords written in a workflow, before it is stored. Only these values are
     * replaced in the text: the author's comments and layout are kept.
     */
    public String seal(String source, String namespace) {
        record Edit(int start, int end, String text) {}
        Map<String, TaskPlugin> types = plugins();
        List<Edit> edits = new ArrayList<>();
        Set<Node> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        if (!(child(new Yaml().compose(new StringReader(source)), "tasks") instanceof SequenceNode tasks)) return source;
        for (Node task : tasks.getValue()) {
            TaskPlugin plugin = child(task, "type") instanceof ScalarNode type ? types.get(type.getValue()) : null;
            if (plugin == null || !plugin.installed()) continue;
            for (List<String> path : Secrets.fields(plugin.schema())) {
                Node node = child(task, "params");
                for (String name : path) node = child(node, name);
                if (!(node instanceof ScalarNode scalar) || scalar.getValue().isEmpty() || Tag.NULL.equals(scalar.getTag()) || !seen.add(node)) continue;
                String value = scalar.getValue(), id = child(task, "id") instanceof ScalarNode found ? found.getValue() : null;
                if (Expressions.hasExpression(value)) continue;
                if (Secrets.isToken(value)) {
                    if (!Secrets.namespaceOf(value).equals(namespace))
                        throw new DefinitionException(id, "The password was saved in another namespace: enter it again");
                    try { secrets.decrypt(value, plugin.type()); } catch (IllegalArgumentException e) { throw new DefinitionException(id, e.getMessage()); }
                    continue;
                }
                int start = source.offsetByCodePoints(0, scalar.getStartMark().getIndex()), end = source.offsetByCodePoints(0, scalar.getEndMark().getIndex());
                edits.add(new Edit(start, end, '"' + secrets.encrypt(value, namespace, plugin.type()) + '"' + (source.substring(start, end).endsWith("\n") ? "\n" : "")));
            }
        }
        if (edits.isEmpty()) return source;
        edits.sort(Comparator.comparingInt(Edit::start).reversed());
        StringBuilder result = new StringBuilder(source);
        for (Edit edit : edits) result.replace(edit.start(), edit.end(), edit.text());
        String sealed = result.toString();
        // Never store a password in clear: the rewritten text must be readable and have nothing left to encrypt.
        try {
            yaml.readTree(sealed);
            if (!sealed.equals(seal(sealed, namespace))) throw new IllegalStateException();
        } catch (Exception e) {
            throw new IllegalArgumentException("Write passwords as plain quoted values: this one cannot be encrypted");
        }
        return sealed;
    }

    private static Node child(Node node, String name) {
        if (!(node instanceof MappingNode map)) return null;
        for (NodeTuple entry : map.getValue())
            if (entry.getKeyNode() instanceof ScalarNode key && key.getValue().equals(name)) return entry.getValueNode();
        return null;
    }

    private void validateFlow(Flow flow) {
        checkLabels(null, flow.name(), flow.description());
        if (flow.scheduleIds() != null && (flow.scheduleIds().size() > 20
                || new HashSet<>(flow.scheduleIds()).size() != flow.scheduleIds().size()))
            throw new IllegalArgumentException("Use up to 20 unique schedule ids");
        if (flow.cron() != null) CronExpression.parse(flow.cron());
        if (flow.concurrency() != null && (flow.concurrency() < 1 || flow.concurrency() > 64))
            throw new IllegalArgumentException("Concurrency must be between 1 and 64");
        if (flow.workerGroup() != null && !flow.workerGroup().equals("default"))
            throw new IllegalArgumentException("Built-in tasks run in the default worker group; application jobs use their own group");
        if ((flow.eventWindowStart() == null) != (flow.eventWindowEnd() == null))
            throw new IllegalArgumentException("Provide both event window boundaries");
        if (flow.eventWindowStart() != null) { LocalTime.parse(flow.eventWindowStart()); LocalTime.parse(flow.eventWindowEnd()); }
        if (flow.inputs() != null && (flow.inputs().size() > 100 || flow.inputs().keySet().stream().anyMatch(k -> !k.matches("[a-zA-Z0-9_]{1,80}"))))
            throw new IllegalArgumentException("Inputs must have valid names (letters, digits, underscores), at most 100");

        Set<String> ids = new HashSet<>();
        for (Flow.Task task : flow.tasks()) {
            if (task.id() == null) throw new DefinitionException(null, "Every task needs a name with at least one letter or digit");
            if (!task.id().matches(ID) || !ids.add(task.id()))
                throw new DefinitionException(task.id(), "Task ids must be valid and unique: " + task.id());
            validateTask(task);
        }
        for (Flow.Task task : flow.tasks()) {
            for (Flow.Dependency dependency : task.dependencyList()) {
                if (dependency.task() == null || !ids.contains(dependency.task()))
                    throw new DefinitionException(task.id(), "Unknown dependency in " + task.id() + ": " + dependency.task());
                if (!Flow.Dependency.MODES.contains(dependency.when()))
                    throw new DefinitionException(task.id(), "Dependency mode must be success, failure or always");
            }
            if (task.startWhen() != null && !Flow.Task.START_MODES.contains(task.startWhen()))
                throw new DefinitionException(task.id(), "startWhen must be all (every link is satisfied) or any (as soon as one link is satisfied)");
            if (new HashSet<>(task.dependencies()).size() != task.dependencyList().size())
                throw new DefinitionException(task.id(), "Duplicate dependency in " + task.id());
        }
        Set<String> done = new HashSet<>();
        while (done.size() < ids.size()) {
            int before = done.size();
            for (Flow.Task task : flow.tasks()) if (done.containsAll(task.dependencies())) done.add(task.id());
            if (before == done.size()) {
                String inCycle = flow.tasks().stream().map(Flow.Task::id).filter(id -> !done.contains(id)).findFirst().orElse(null);
                throw new DefinitionException(inCycle, "Dependency cycle detected");
            }
        }
    }

    private void validateTask(Flow.Task task) {
        String id = task.id();
        TaskPlugin plugin = task.type() == null ? null : plugins().get(task.type());
        if (plugin == null && !"subflow".equals(task.type()) && !"job".equals(task.type())) throw new DefinitionException(id, "Unknown plugin: " + task.type());
        if (task.retryCount() < 0 || task.retryCount() > 10 || task.timeout() < 1 || task.timeout() > 86400)
            throw new DefinitionException(id, "Retries: 0–10; timeoutSeconds: 1–86400");
        if (task.retryDelay() < 0 || task.retryDelay() > 3600) throw new DefinitionException(id, "Retry delay: 0–3600 seconds");
        if (task.forEach() != null && (task.forEach().isEmpty() || task.forEach().size() > 100 || task.forEach().stream().anyMatch(Objects::isNull)))
            throw new DefinitionException(id, "forEach requires 1–100 string items");
        checkExpressions(task);
        checkLabels(id, task.name(), task.description());
        switch (task.type()) {
            case "subflow" -> {
                if (task.workflow() == null || !task.workflow().matches(Namespaces.REF)) throw new DefinitionException(id, "Subflow task requires workflow id (other.id for another namespace)");
                if (task.forEach() != null || task.retryCount() > 0) throw new DefinitionException(id, "Subflows do not support forEach or retries");
            }
            case "job" -> validateJob(task);
            default -> {
                if (plugin.installed()) validateParams(task, plugin.schema(), "plugin " + task.type());
                plugin.validate(task);
            }
        }
        if (!"job".equals(task.type()) && (plugin == null || !plugin.installed()) && task.params() != null)
            throw new DefinitionException(id, "params is reserved for application jobs and installed plugins");
    }

    /** Expressions of the condition and of the ƒx fields: syntax, variables and functions. Values are only known at run time. */
    private static void checkExpressions(Flow.Task task) {
        try {
            Expressions.checkCondition(task.condition());
            Expressions.checkTemplate(task.command());
            Expressions.checkTemplate(task.url());
            Expressions.checkTemplate(task.body());
            if (task.headers() != null) task.headers().values().forEach(Expressions::checkTemplate);
            checkTemplates(task.params());
        } catch (Expressions.ExpressionException e) {
            throw new DefinitionException(task.id(), e.getMessage());
        }
    }

    private static void checkTemplates(Object value) {
        if (value instanceof String text) Expressions.checkTemplate(text);
        else if (value instanceof Map<?, ?> map) map.values().forEach(Definitions::checkTemplates);
        else if (value instanceof List<?> list) list.forEach(Definitions::checkTemplates);
    }

    private void validateJob(Flow.Task task) {
        if (task.job() == null || task.job().isBlank()) throw new DefinitionException(task.id(), "Job task requires job name");
        JobDefinition job = jobs.findById(task.job()).orElseThrow(() -> new DefinitionException(task.id(),
                "Unknown job: " + task.job() + ". Start the application that publishes it, then retry."));
        validateParams(task, readJson(job.paramsSchema), "job " + task.job());
    }

    private static void validateParams(Flow.Task task, Map<String, Object> schema, String owner) {
        @SuppressWarnings("unchecked") Map<String, Object> properties = (Map<String, Object>) schema.getOrDefault("properties", Map.of());
        @SuppressWarnings("unchecked") List<String> required = (List<String>) schema.getOrDefault("required", List.of());
        Map<String, Object> params = task.params() == null ? Map.of() : task.params();
        for (String name : params.keySet())
            if (!properties.containsKey(name)) throw new DefinitionException(task.id(), "Unknown parameter '" + name + "' for " + owner);
        for (String name : required)
            if (params.get(name) == null) throw new DefinitionException(task.id(), "Missing parameter '" + name + "' for " + owner);
    }

    public String snapshot(Flow flow) {
        try { return yaml.writeValueAsString(flow); } catch (Exception e) { throw new IllegalArgumentException(e.getMessage()); }
    }

    /** Reads a validated snapshot. Cached by content hash: compiling the same definition twice is free. */
    public Flow compile(String snapshot, String hash) {
        String key = hash == null ? hash(snapshot) : hash;
        Flow flow = compiled.get(key);
        if (flow != null) return flow;
        try {
            flow = yaml.readValue(snapshot, Flow.class);
        } catch (Exception e) {
            throw new IllegalStateException("Corrupted definition snapshot: " + e.getMessage(), e);
        }
        if (compiled.size() >= CACHE_SIZE) compiled.clear();
        compiled.put(key, flow);
        return flow;
    }

    public static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Evaluates the ${...} expressions of job parameters ({@code ${inputs.name}}, {@code ${item}},
     * {@code ${format(today(), 'yyyyMMdd')}}…), see {@link Expressions}.
     *
     * @throws Expressions.ExpressionException when an expression cannot be evaluated
     */
    public static Object interpolate(Object value, Map<String, String> inputs, String item, String executionId) {
        if (value instanceof String text) return Expressions.render(text, inputs, item, executionId);
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((k, v) -> result.put(String.valueOf(k), interpolate(v, inputs, item, executionId)));
            return result;
        }
        if (value instanceof List<?> list) return list.stream().map(v -> interpolate(v, inputs, item, executionId)).toList();
        return value;
    }

    /** Copy of a task with ${...} replaced in the fields that built-in types read directly (command, URL, headers, body). */
    @SuppressWarnings("unchecked")
    public static Flow.Task interpolate(Flow.Task task, Map<String, String> inputs, String item, String executionId) {
        Map<String, String> headers = task.headers() == null ? null : (Map<String, String>) (Map<?, ?>) interpolate(task.headers(), inputs, item, executionId);
        return task.with(task.type(), (String) interpolate(task.command(), inputs, item, executionId),
                (String) interpolate(task.url(), inputs, item, executionId), task.method(), headers,
                (String) interpolate(task.body(), inputs, item, executionId), task.workflow(), task.job(), task.params(),
                task.workerGroup(), task.condition(), task.retries(), task.retryDelaySeconds(), task.timeoutSeconds(),
                task.continueOnFailure(), task.forEach(), task.description());
    }

    public Map<String, Object> readJson(String source) {
        if (source == null || source.isBlank()) return Map.of();
        try { return json.readValue(source, new TypeReference<>() {}); } catch (Exception e) { return Map.of(); }
    }

    /**
     * Namespaces other than the workflow's own that its jobs point to.
     * Subflows are checked separately (execution rights on the target workflow).
     */
    public Set<String> foreignNamespaces(String source) {
        Flow flow;
        try { flow = yaml.readValue(source, Flow.class); } catch (Exception e) { throw new IllegalArgumentException("Invalid YAML: " + e.getMessage()); }
        Set<String> result = new TreeSet<>();
        String namespace = flow.ns();
        if (flow.tasks() != null) for (Flow.Task task : flow.tasks()) foreignJobNamespace(task, namespace).ifPresent(result::add);
        return result;
    }

    /** Keys of the jobs a saved workflow runs; nothing for a definition that can no longer be read. */
    public Set<String> jobKeys(String source) {
        Set<String> keys = new TreeSet<>();
        try {
            Flow flow = yaml.readValue(source, Flow.class);
            for (Flow.Task task : flow.tasks())
                if ("job".equals(task.type()) && task.job() != null) findJob(task.job(), flow.ns()).ifPresent(job -> keys.add(job.name));
        } catch (Exception unreadable) { /* such a workflow cannot run anyway */ }
        return keys;
    }

    /** Namespace of the job a task runs, unless it is the task's own or the default one, whose jobs are shared. */
    public Optional<String> foreignJobNamespace(Flow.Task task, String namespace) {
        if (!"job".equals(task.type())) return Optional.empty();
        return findJob(task.job(), namespace).map(job -> job.namespace)
                .filter(target -> !target.equals(Namespaces.DEFAULT) && !target.equals(namespace));
    }

    /**
     * Resolves a job reference: the job of the given namespace first, then the exact key, which reaches shared
     * jobs ({@code send-mail}) and other namespaces ({@code ops.restart}). Ids of shared jobs may contain
     * dots, so the namespace of a job is read from its definition, never deduced from its key.
     */
    private Optional<JobDefinition> findJob(String ref, String namespace) {
        if (ref == null || ref.isBlank()) return Optional.empty();
        Optional<JobDefinition> found = jobs.findById(Namespaces.key(namespace, ref));
        if (found.isEmpty()) found = jobs.findById(ref);
        if (found.isEmpty() && ref.startsWith(Namespaces.DEFAULT + ".")) found = jobs.findById(ref.substring(Namespaces.DEFAULT.length() + 1));
        return found;
    }

    /** Qualifies a subflow target written relative to {@code namespace}. */
    private static Flow.Task qualifySubflow(Flow.Task task, String namespace) {
        if (!"subflow".equals(task.type()) || task.workflow() == null) return task;
        return task.with(task.type(), task.command(), task.url(), task.method(), task.headers(), task.body(),
                Namespaces.qualify(task.workflow(), namespace), task.job(), task.params(), task.workerGroup(), task.condition(),
                task.retries(), task.retryDelaySeconds(), task.timeoutSeconds(), task.continueOnFailure(), task.forEach(), task.description());
    }

    private Flow.Task resolve(Flow.Task task, String namespace) { return resolveJob(qualifySubflow(task, namespace), namespace); }

    /** Replaces a job reference with the job's key and fills the worker group and execution defaults from the catalog published by its application. */
    private Flow.Task resolveJob(Flow.Task task, String namespace) {
        if (!"job".equals(task.type()) || task.job() == null) return task;
        return findJob(task.job(), namespace).map(job -> task.with(task.type(), task.command(), task.url(), task.method(), task.headers(), task.body(),
                task.workflow(), job.name, task.params(), job.workerGroup, task.condition(),
                task.retries() == null ? job.retries : task.retries(),
                task.retryDelaySeconds() == null ? job.retryDelaySeconds : task.retryDelaySeconds(),
                task.timeoutSeconds() == null ? job.timeoutSeconds : task.timeoutSeconds(),
                task.continueOnFailure(), task.forEach(), task.description())).orElse(task);
    }
}
