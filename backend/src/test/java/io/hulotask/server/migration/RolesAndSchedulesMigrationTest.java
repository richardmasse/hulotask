package io.hulotask.server.migration;

import static org.assertj.core.api.Assertions.*;

import java.sql.*;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.*;

/** Upgrades a database with the former roles and with schedules in namespaces. */
class RolesAndSchedulesMigrationTest {
    private static final String URL = "jdbc:h2:mem:roles-migration;DB_CLOSE_DELAY=-1";

    private static FluentConfiguration flyway() {
        return Flyway.configure().dataSource(URL, "sa", "").locations("classpath:db/migration/h2");
    }
    private static void run(Connection sql, String statement, String... values) throws SQLException {
        try (PreparedStatement prepared = sql.prepareStatement(statement)) {
            for (int i = 0; i < values.length; i++) prepared.setString(i + 1, values[i]);
            prepared.executeUpdate();
        }
    }
    /** Rows of a query, their columns joined with commas. */
    private static List<String> rows(Connection sql, String query) throws SQLException {
        List<String> result = new ArrayList<>();
        try (Statement statement = sql.createStatement(); ResultSet rows = statement.executeQuery(query)) {
            while (rows.next()) {
                List<String> row = new ArrayList<>();
                for (int i = 1; i <= rows.getMetaData().getColumnCount(); i++) row.add(rows.getString(i));
                result.add(String.join(",", row));
            }
        }
        return result;
    }
    private static void schedule(Connection sql, String id, String namespace, String name) throws SQLException {
        run(sql, "insert into schedule_definition (id, namespace, name, kind, enabled, every_weeks, month_day, every_months, interval_value, version) values (?, ?, ?, 'STARTUP', true, 1, 1, 1, 1, 0)", id, namespace, name);
    }
    private static void workflow(Connection sql, String id, String namespace, String yaml) throws SQLException {
        run(sql, "insert into workflow (id, namespace, yaml, enabled, version) values (?, ?, ?, true, 0)", id, namespace, yaml);
    }
    private static void grant(Connection sql, String scope, String workflow, String execution) throws SQLException {
        run(sql, "insert into user_resource_grant (username, workflow_id, workflow_role, execution_role) values ('user', ?, ?, ?)", scope, workflow, execution);
    }

    @Test void upgradesRolesAndSharesSchedules() throws Exception {
        flyway().target("6").load().migrate();
        try (Connection sql = DriverManager.getConnection(URL, "sa", "")) {
            // The columns as the 0.1 release (Hibernate) created them.
            for (String column : List.of("app_user alter column role", "user_resource_grant alter column workflow_role", "user_resource_grant alter column execution_role"))
                run(sql, "alter table " + column + " set data type enum('ADMIN', 'NONE', 'READER', 'RUN')");
            run(sql, "insert into app_user (username, role, enabled, password_hash, version) values ('root', 'ADMIN', true, 'x', 0)");
            run(sql, "insert into app_user (username, role, enabled, password_hash, version) values ('user', 'RUN', true, 'x', 0)");
            grant(sql, "*", "ADMIN", "NONE");
            grant(sql, "finance.*", "ADMIN", "ADMIN");
            grant(sql, "finance.a", "ADMIN", "READER");
            grant(sql, "b", "RUN", "ADMIN");
            grant(sql, "c", "NONE", "NONE");
            grant(sql, "d", "RUN", "READER");

            schedule(sql, "nightly", "default", "Nightly");
            schedule(sql, "finance.nightly", "finance", "Nightly");
            schedule(sql, "finance.weekly", "finance", "Weekly");
            schedule(sql, "ops.boot", "ops", "Boot");
            schedule(sql, "dev.boot", "dev", "Boot");
            schedule(sql, "ops.lost", "ops", "Lost");
            workflow(sql, "main", "default", "id: main\nscheduleIds: [nightly, finance.nightly] # both\ntasks: []\n");
            workflow(sql, "finance.a", "finance", "# kept\nid: a\nnamespace: finance\nscheduleIds:\n  - nightly # why\n  - weekly\n  - default.nightly\ntasks: []\n");
            workflow(sql, "ops.a", "ops", "id: a\nnamespace: ops\nscheduleIds: ['boot', missing]\ntasks: []\n");
            workflow(sql, "dangling", "default", "id: dangling\nscheduleIds: [lost]\ntasks: []\n");
            workflow(sql, "plain", "default", "id: plain # untouched\nscheduleIds: [nightly]\ntasks: []\n");
            workflow(sql, "broken", "default", "id: [");
            run(sql, "insert into schedule_binding (id, workflow_id, schedule_id, schedule_version, version) values ('finance.a:finance.nightly', 'finance.a', 'finance.nightly', 0, 0)");
            run(sql, "insert into schedule_binding (id, workflow_id, schedule_id, schedule_version, version) values ('finance.a:nightly', 'finance.a', 'nightly', 0, 0)");
            run(sql, "insert into execution (id, workflow_id, depth, schedule_id, occurrence_key, version) values ('run', 'finance.a', 0, 'finance.nightly', 'finance.a|finance.nightly|2026-01-01T00:00:00Z', 0)");

            flyway().javaMigrations(new V9__Shared_schedules()).load().migrate();

            assertThat(rows(sql, "select username, role from app_user order by username")).containsExactly("root,SUPER_ADMIN", "user,RUN");
            assertThat(rows(sql, "select workflow_id, workflow_role, execution_role from user_resource_grant")).containsExactlyInAnyOrder(
                    "*,ADMIN,RUN", "finance.*,ADMIN,RUN", "finance.a,WRITER,RUN", "b,READER,RUN", "c,NONE,NONE", "d,READER,READER");

            assertThat(rows(sql, "select id, name from schedule_definition")).containsExactlyInAnyOrder("nightly,Nightly", "finance-nightly,Nightly (finance)",
                    "weekly,Weekly", "ops-boot,Boot (ops)", "dev-boot,Boot (dev)", "ops-lost,Lost (ops)");
            Map<String, String> yaml = new HashMap<>();
            try (Statement statement = sql.createStatement(); ResultSet rows = statement.executeQuery("select id, yaml from workflow")) {
                while (rows.next()) yaml.put(rows.getString(1), rows.getString(2));
            }
            assertThat(yaml.get("main")).isEqualTo("id: main\nscheduleIds: [nightly, \"finance-nightly\"] # both\ntasks: []\n");
            assertThat(yaml.get("finance.a")).isEqualTo("# kept\nid: a\nnamespace: finance\nscheduleIds:\n  - \"finance-nightly\" # why\n  - weekly\n  - \"nightly\"\ntasks: []\n");
            assertThat(yaml.get("ops.a")).contains("scheduleIds: [\"ops-boot\", missing]");
            assertThat(yaml.get("dangling")).contains("scheduleIds: [lost]"); // still missing, not the one of ops
            assertThat(yaml.get("plain")).isEqualTo("id: plain # untouched\nscheduleIds: [nightly]\ntasks: []\n");
            assertThat(yaml.get("broken")).isEqualTo("id: [");
            assertThat(rows(sql, "select id, schedule_id from schedule_binding")).containsExactlyInAnyOrder("finance.a:finance-nightly,finance-nightly", "finance.a:nightly,nightly");
            assertThat(rows(sql, "select schedule_id, occurrence_key from execution")).containsExactly("finance-nightly,finance.a|finance-nightly|2026-01-01T00:00:00Z");
        }
    }

    @Test void newIdsAreAlwaysFreeAndShortEnough() {
        String longId = "x".repeat(80);
        Set<String> keys = new TreeSet<>(List.of("a", "f.a", "f-a", "o.a", longId, "f." + longId, "f-" + "x".repeat(78)));
        Map<String, String> ids = V9__Shared_schedules.allocate(keys, Set.of());
        assertThat(ids).containsEntry("a", "a").containsEntry("f-a", "f-a").containsEntry("f.a", "f-a-2").containsEntry("o.a", "o-a");
        assertThat(ids.values()).doesNotHaveDuplicates().allMatch(id -> id.matches("[a-zA-Z0-9_-]{1,80}"));
    }
}
