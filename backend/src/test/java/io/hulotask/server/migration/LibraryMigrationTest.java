package io.hulotask.server.migration;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.hulotask.server.security.Secrets;
import io.hulotask.server.workflow.Flow;
import java.sql.*;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;

/** Upgrades a database in which workflows refer to library tasks. */
class LibraryMigrationTest {
    private static final String URL = "jdbc:h2:mem:library-migration;DB_CLOSE_DELAY=-1";
    private final Secrets secrets = new Secrets("a-test-secret-key");
    private final ObjectMapper yaml = new ObjectMapper(new YAMLFactory());

    private static void insert(Connection sql, String table, String id, String namespace, String source) throws SQLException {
        String columns = table.equals("workflow") ? "id, namespace, yaml, enabled, version" : "id, namespace, yaml, version";
        try (PreparedStatement insert = sql.prepareStatement("insert into " + table + " (" + columns + ") values (?, ?, ?, " + (table.equals("workflow") ? "true, " : "") + "0)")) {
            insert.setString(1, id); insert.setString(2, namespace); insert.setString(3, source);
            insert.executeUpdate();
        }
    }
    private static String stored(Connection sql, String id) throws SQLException {
        try (PreparedStatement query = sql.prepareStatement("select yaml from workflow where id = ?")) {
            query.setString(1, id);
            try (ResultSet row = query.executeQuery()) { row.next(); return row.getString(1); }
        }
    }

    @Test void copiesLibraryTasksIntoTheWorkflowsThatUseThem() throws Exception {
        Flyway.configure().dataSource(URL, "sa", "").locations("classpath:db/migration/h2").target("4").load().migrate();
        try (Connection sql = DriverManager.getConnection(URL, "sa", "")) {
            insert(sql, "task_definition", "hello", "default", "id: hello\nname: Hello\ntype: shell\ncommand: |\n  echo one\n\n  echo two\ntimeoutSeconds: 30\nretries: 2\n");
            insert(sql, "task_definition", "shared.call", "shared", "id: call\ntype: subflow\nworkflow: child\n");
            insert(sql, "task_definition", "shared.vault", "shared",
                    "id: vault\ntype: vault\nparams: {to: {password: '" + secrets.encrypt("s3cret", "shared", "vault") + "'}}\n");
            insert(sql, "workflow", "block", "default", "# kept\nid: block\ntasks:\n  - id: a\n    taskRef: hello # why\n    timeoutSeconds: 5\n  - id: b\n    dependsOn: [a]\n    taskRef: hello\n");
            insert(sql, "workflow", "flow", "default", "{id: flow, tasks: [{id: a, name: Mine, taskRef: hello}, {id: c, taskRef: shared.call}]}");
            insert(sql, "workflow", "finance.far", "finance", "id: far\nnamespace: finance\ntasks:\n- {id: a, taskRef: shared.vault}\n- id: b\n  taskRef: default.hello\n");
            insert(sql, "workflow", "broken", "default", "id: broken\ntasks:\n  - id: a\n    taskRef: missing\n");
            insert(sql, "workflow", "plain", "default", "id: plain # untouched\ntasks: [{id: a, type: shell, command: echo}]\n");

            Flyway.configure().dataSource(URL, "sa", "").locations("classpath:db/migration/h2").javaMigrations(new V5__Inline_library_tasks(secrets)).load().migrate();

            String block = stored(sql, "block");
            assertThat(block).startsWith("# kept\nid: block\n").contains("# why").doesNotContain("taskRef");
            Flow flow = yaml.readValue(block, Flow.class);
            Flow.Task a = flow.task("a").orElseThrow(), b = flow.task("b").orElseThrow();
            assertThat(a.command()).isEqualTo("echo one\n\necho two\n");
            assertThat(List.of(a.type(), a.name(), a.timeout(), a.retryCount())).isEqualTo(List.of("shell", "Hello", 5, 2));
            assertThat(b.timeout()).isEqualTo(30);
            assertThat(b.dependencies()).containsExactly("a");

            flow = yaml.readValue(stored(sql, "flow"), Flow.class);
            assertThat(flow.task("a").orElseThrow().name()).isEqualTo("Mine");
            assertThat(flow.task("a").orElseThrow().command()).contains("echo two");
            assertThat(flow.task("c").orElseThrow().workflow()).isEqualTo("shared.child");

            flow = yaml.readValue(stored(sql, "finance.far"), Flow.class);
            String token = (String) ((Map<?, ?>) flow.task("a").orElseThrow().params().get("to")).get("password");
            assertThat(Secrets.namespaceOf(token)).isEqualTo("finance");
            assertThat(secrets.decrypt(token, "vault")).isEqualTo("s3cret");
            assertThat(flow.task("b").orElseThrow().type()).isEqualTo("shell");

            assertThat(stored(sql, "broken")).contains("taskRef: missing");
            assertThat(stored(sql, "plain")).isEqualTo("id: plain # untouched\ntasks: [{id: a, type: shell, command: echo}]\n");
        }
    }

    @Test void keepsJobsOfTheLibraryNamespace() throws Exception {
        var library = Map.of("ops.r", new V5__Inline_library_tasks.LibraryTask("id: r\ntype: job\njob: restart\n", "ops"));
        String source = "id: w\ntasks:\n  - id: a\n    taskRef: ops.r\n";
        var migration = new V5__Inline_library_tasks(secrets);
        assertThat(migration.inline(source, "default", library, Set.of("ops.restart")::contains)).contains("ops.restart");
        assertThat(migration.inline(source, "default", library, Set.of("restart")::contains)).doesNotContain("ops.restart").contains("restart");
    }
}
