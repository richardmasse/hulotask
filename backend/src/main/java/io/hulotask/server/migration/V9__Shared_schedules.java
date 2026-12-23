package io.hulotask.server.migration;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator;
import io.hulotask.server.namespace.Namespaces;
import java.io.StringReader;
import java.sql.*;
import java.util.*;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.nodes.*;

/**
 * Schedules are shared by every namespace: {@code finance.nightly} becomes {@code nightly}, or
 * {@code finance-nightly} when another namespace also has a {@code nightly}. No schedule is merged or
 * dropped; bindings, history and workflow definitions follow the new ids.
 */
@Component
public class V9__Shared_schedules extends BaseJavaMigration {
    private static final Logger log = LoggerFactory.getLogger(V9__Shared_schedules.class);
    private static final int MAX_ID = 80, MAX_NAME = 200;

    private final ObjectMapper yaml = new ObjectMapper(new YAMLFactory().disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
            .disable(YAMLGenerator.Feature.SPLIT_LINES));

    @Override public void migrate(Context context) throws Exception {
        Connection sql = context.getConnection();
        Map<String, String> names = new TreeMap<>();
        Map<String, String[]> workflows = new TreeMap<>();
        try (Statement statement = sql.createStatement()) {
            try (ResultSet rows = statement.executeQuery("select id, name from schedule_definition")) {
                while (rows.next()) names.put(rows.getString(1), rows.getString(2));
            }
            try (ResultSet rows = statement.executeQuery("select id, yaml, namespace from workflow")) {
                while (rows.next()) workflows.put(rows.getString(1), new String[] {rows.getString(2), Namespaces.normalize(rows.getString(3))});
            }
        }
        Set<String> missing = new TreeSet<>();
        for (var workflow : workflows.entrySet())
            for (String key : references(workflow.getValue()[0], workflow.getValue()[1]))
                if (!names.containsKey(key)) {
                    missing.add(key);
                    log.warn("Workflow {} refers to a schedule that does not exist: {}", workflow.getKey(), key);
                }
        Map<String, String> ids = allocate(names.keySet(), missing);
        renameSchedules(sql, names, ids);
        updateWorkflows(sql, workflows, ids);
        try (Statement statement = sql.createStatement()) {
            statement.execute("drop index if exists ix_schedule_namespace");
            statement.execute("alter table schedule_definition drop column if exists namespace");
        }
    }

    /**
     * New id of every former key. Those of the default namespace do not change; the others lose their prefix
     * unless the short id is ambiguous. References to missing schedules take part, so that they never end up
     * pointing to a schedule they did not mean.
     */
    static Map<String, String> allocate(Set<String> existing, Set<String> missing) {
        Map<String, String> ids = new TreeMap<>();
        List<String> prefixed = new ArrayList<>();
        Map<String, Integer> claims = new HashMap<>();
        for (Set<String> keys : List.of(existing, missing))
            for (String key : keys) {
                if (key.indexOf('.') < 0) ids.put(key, key); else prefixed.add(key);
                claims.merge(Namespaces.local(key), 1, Integer::sum);
            }
        Set<String> taken = new HashSet<>(claims.keySet());
        for (String key : prefixed) {
            String id = Namespaces.local(key);
            if (claims.get(id) > 1) {
                String base = shorten(Namespaces.of(key) + "-" + id, MAX_ID);
                id = base;
                for (int n = 2; !taken.add(id); n++) id = shorten(base, MAX_ID - 1 - String.valueOf(n).length()) + "-" + n;
            }
            ids.put(key, id);
        }
        return ids;
    }

    private static String shorten(String text, int length) { return text.length() <= length ? text : text.substring(0, length); }

    private static void renameSchedules(Connection sql, Map<String, String> names, Map<String, String> ids) throws SQLException {
        try (PreparedStatement schedule = sql.prepareStatement("update schedule_definition set id = ?, name = ? where id = ?");
             PreparedStatement binding = sql.prepareStatement("update schedule_binding set id = workflow_id || ':' || ?, schedule_id = ? where schedule_id = ?");
             PreparedStatement history = sql.prepareStatement("update execution set schedule_id = ?, occurrence_key = replace(occurrence_key, ?, ?) where schedule_id = ?")) {
            for (var entry : names.entrySet()) {
                String key = entry.getKey(), id = ids.get(key), name = entry.getValue();
                if (id.equals(key)) continue;
                if (!id.equals(Namespaces.local(key)) && name != null) { // same id elsewhere: tell them apart in the lists
                    String suffix = " (" + Namespaces.of(key) + ")";
                    name = shorten(name, MAX_NAME - suffix.length()) + suffix;
                }
                schedule.setString(1, id); schedule.setString(2, name); schedule.setString(3, key);
                schedule.executeUpdate();
                binding.setString(1, id); binding.setString(2, id); binding.setString(3, key);
                binding.executeUpdate();
                history.setString(1, id); history.setString(2, "|" + key + "|"); history.setString(3, "|" + id + "|"); history.setString(4, key);
                history.executeUpdate();
                log.info("Schedule {} is now shared by every namespace, under the id {}", key, id);
            }
        }
    }

    private void updateWorkflows(Connection sql, Map<String, String[]> workflows, Map<String, String> ids) throws SQLException {
        try (PreparedStatement update = sql.prepareStatement("update workflow set yaml = ? where id = ?")) {
            for (var workflow : workflows.entrySet()) {
                String source = workflow.getValue()[0], converted;
                try {
                    converted = rewrite(source, workflow.getValue()[1], ids);
                } catch (Exception e) { // an unusable definition must not prevent the server from starting
                    log.warn("The schedules of workflow {} could not be updated: {}", workflow.getKey(), e.getMessage());
                    continue;
                }
                if (converted.equals(source)) continue;
                update.setString(1, converted);
                update.setString(2, workflow.getKey());
                update.executeUpdate();
            }
        }
    }

    /** Former keys of the schedules a definition refers to; none when it cannot be read. */
    private List<String> references(String source, String namespace) {
        List<String> keys = new ArrayList<>();
        try {
            if (yaml.readTree(source).get("scheduleIds") instanceof ArrayNode list)
                for (JsonNode ref : list) if (ref.asText().matches(Namespaces.REF)) keys.add(Namespaces.qualify(ref.asText(), namespace));
        } catch (Exception unreadable) { /* reported when it is converted */ }
        return keys;
    }

    /** Writes the new ids in {@code scheduleIds}; the author's comments and layout are kept. */
    String rewrite(String source, String namespace, Map<String, String> ids) throws Exception {
        JsonNode expected = yaml.readTree(source);
        if (!(expected.get("scheduleIds") instanceof ArrayNode refs)) return source;
        Map<Integer, String> changes = new TreeMap<>(Comparator.reverseOrder()); // from the end, so that earlier positions stay right
        for (int i = 0; i < refs.size(); i++) {
            String ref = refs.get(i).asText(), id = ids.get(Namespaces.qualify(ref, namespace));
            if (id == null || id.equals(ref)) continue;
            refs.set(i, TextNode.valueOf(id));
            changes.put(i, id);
        }
        if (changes.isEmpty()) return source;
        try {
            StringBuilder text = new StringBuilder(source);
            List<Node> nodes = scheduleNodes(new Yaml().compose(new StringReader(source)));
            changes.forEach((index, id) -> {
                Node node = nodes.get(index);
                text.replace(source.offsetByCodePoints(0, node.getStartMark().getIndex()), source.offsetByCodePoints(0, node.getEndMark().getIndex()), '"' + id + '"');
            });
            if (yaml.readTree(text.toString()).equals(expected)) return text.toString();
        } catch (RuntimeException | java.io.IOException unusual) { /* rewritten below */ }
        return yaml.writeValueAsString(expected);
    }

    private static List<Node> scheduleNodes(Node root) {
        for (NodeTuple entry : ((MappingNode) root).getValue())
            if (entry.getKeyNode() instanceof ScalarNode key && key.getValue().equals("scheduleIds") && entry.getValueNode() instanceof SequenceNode list)
                return list.getValue();
        return List.of();
    }
}
