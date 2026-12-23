package io.hulotask.server.migration;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator;
import io.hulotask.server.namespace.Namespaces;
import io.hulotask.server.security.Secrets;
import java.io.StringReader;
import java.sql.*;
import java.util.*;
import java.util.function.Predicate;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.nodes.*;

/**
 * The task library no longer exists: copies each library task into the workflows that referred to it
 * ({@code taskRef}), so that they run as before. The {@code task_definition} table is left in place, unused.
 */
@Component
public class V5__Inline_library_tasks extends BaseJavaMigration {
    private static final Logger log = LoggerFactory.getLogger(V5__Inline_library_tasks.class);
    private static final int MAX_LENGTH = 200_000;

    record LibraryTask(String yaml, String namespace) {}

    private final ObjectMapper yaml = new ObjectMapper(new YAMLFactory().disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
            .disable(YAMLGenerator.Feature.SPLIT_LINES));
    private final Secrets secrets;

    public V5__Inline_library_tasks(Secrets secrets) { this.secrets = secrets; }

    @Override public void migrate(Context context) throws Exception {
        Connection sql = context.getConnection();
        Map<String, LibraryTask> library = new HashMap<>();
        Set<String> jobs = new HashSet<>();
        Map<String, String[]> workflows = new TreeMap<>();
        try (Statement statement = sql.createStatement()) {
            try (ResultSet rows = statement.executeQuery("select id, yaml, namespace from task_definition")) {
                while (rows.next()) library.put(rows.getString(1), new LibraryTask(rows.getString(2), rows.getString(3)));
            }
            try (ResultSet rows = statement.executeQuery("select name from job_definition")) {
                while (rows.next()) jobs.add(rows.getString(1));
            }
            try (ResultSet rows = statement.executeQuery("select id, yaml, namespace from workflow")) {
                while (rows.next()) workflows.put(rows.getString(1), new String[] {rows.getString(2), rows.getString(3)});
            }
        }
        try (PreparedStatement update = sql.prepareStatement("update workflow set yaml = ? where id = ?")) {
            for (var workflow : workflows.entrySet()) {
                String source = workflow.getValue()[0];
                if (source == null || !source.contains("taskRef")) continue;
                try {
                    String converted = inline(source, Namespaces.normalize(workflow.getValue()[1]), library, jobs::contains);
                    if (converted.equals(source)) continue;
                    if (converted.length() > MAX_LENGTH) throw new IllegalArgumentException("the converted definition is too large");
                    update.setString(1, converted);
                    update.setString(2, workflow.getKey());
                    update.executeUpdate();
                    log.info("Workflow {}: library tasks copied into the definition", workflow.getKey());
                } catch (Exception e) { // an unusable definition must not prevent the server from starting
                    log.warn("Workflow {} still refers to the removed task library: {}", workflow.getKey(), e.getMessage());
                }
            }
        }
    }

    /** Replaces every {@code taskRef} with the library task's content; settings of the workflow's own task win. */
    String inline(String source, String namespace, Map<String, LibraryTask> library, Predicate<String> jobExists) throws Exception {
        JsonNode expected = yaml.readTree(source);
        if (!(expected.get("tasks") instanceof ArrayNode tasks)) return source;
        Node root = new Yaml().compose(new StringReader(source));
        StringBuilder text = new StringBuilder(source);
        for (int i = tasks.size() - 1; i >= 0; i--) { // from the end, so that earlier positions stay right
            if (!(tasks.get(i) instanceof ObjectNode task) || !task.hasNonNull("taskRef")) continue;
            String ref = task.get("taskRef").asText();
            LibraryTask found = library.get(Namespaces.qualify(ref, namespace));
            if (found == null) throw new IllegalArgumentException("unknown library task " + ref);
            ObjectNode added = content(found, namespace, jobExists);
            task.remove("taskRef");
            added.remove(List.copyOf(fieldNames(task)));
            task.setAll(added);
            replace(text, source, taskNode(root, i), added);
        }
        // The text keeps the author's comments and layout when it says exactly what is expected.
        try { if (yaml.readTree(text.toString()).equals(expected)) return text.toString(); } catch (Exception unusual) { /* rewritten below */ }
        return yaml.writeValueAsString(expected);
    }

    private static List<String> fieldNames(ObjectNode task) {
        List<String> names = new ArrayList<>();
        task.fields().forEachRemaining(field -> { if (!field.getValue().isNull()) names.add(field.getKey()); });
        return names;
    }

    /** What the library task runs, with the references and passwords of its namespace written for the workflow's. */
    private ObjectNode content(LibraryTask library, String namespace, Predicate<String> jobExists) throws Exception {
        ObjectNode task = (ObjectNode) yaml.readTree(library.yaml());
        task.remove(List.of("id", "taskRef", "dependsOn", "startWhen"));
        String own = Namespaces.normalize(library.namespace());
        if (own.equals(namespace)) return task;
        if (task.hasNonNull("workflow")) {
            String key = Namespaces.qualify(task.get("workflow").asText(), own);
            task.put("workflow", Namespaces.of(key).equals(namespace) ? Namespaces.local(key) : Namespaces.of(key) + "." + Namespaces.local(key));
        }
        if (task.hasNonNull("job") && jobExists.test(Namespaces.key(own, task.get("job").asText())))
            task.put("job", Namespaces.key(own, task.get("job").asText()));
        if (task.hasNonNull("params")) task.set("params", reseal(task.get("params"), namespace, task.path("type").asText()));
        return task;
    }

    private JsonNode reseal(JsonNode value, String namespace, String type) {
        if (value.isTextual() && Secrets.isToken(value.asText())) return TextNode.valueOf(secrets.encrypt(secrets.decrypt(value.asText(), type), namespace, type));
        if (value instanceof ObjectNode object) object.properties().forEach(field -> field.setValue(reseal(field.getValue(), namespace, type)));
        return value;
    }

    private static Node taskNode(Node root, int index) {
        for (NodeTuple entry : ((MappingNode) root).getValue())
            if (entry.getKeyNode() instanceof ScalarNode key && key.getValue().equals("tasks") && entry.getValueNode() instanceof SequenceNode list)
                return list.getValue().get(index);
        return null;
    }

    private void replace(StringBuilder text, String source, Node task, ObjectNode content) throws Exception {
        if (!(task instanceof MappingNode map)) return;
        for (NodeTuple entry : map.getValue()) {
            if (!(entry.getKeyNode() instanceof ScalarNode key) || !key.getValue().equals("taskRef")) continue;
            int start = source.offsetByCodePoints(0, key.getStartMark().getIndex());
            int end = source.offsetByCodePoints(0, entry.getValueNode().getEndMark().getIndex());
            String block = yaml.writeValueAsString(content).stripTrailing();
            text.replace(start, end, block.replace("\n", "\n" + " ".repeat(key.getStartMark().getColumn())));
        }
    }
}
