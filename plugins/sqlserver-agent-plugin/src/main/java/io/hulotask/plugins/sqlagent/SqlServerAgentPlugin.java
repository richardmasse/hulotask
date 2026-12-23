package io.hulotask.plugins.sqlagent;

import com.microsoft.sqlserver.jdbc.SQLServerDriver;
import io.hulotask.plugin.*;
import java.sql.*;
import java.util.*;

/**
 * Starts a SQL Server Agent job, follows its steps in the task log and ends with its outcome.
 *
 * <p>Servers are named connections declared in {@code sqlserver-agent.properties}:</p>
 * <pre>
 * connection.prod.url=jdbc:sqlserver://sql01:1433;encrypt=true
 * connection.prod.user=orchestrator
 * connection.prod.password=${SQLAGENT_PROD_PASSWORD}
 * connection.prod.namespaces=finance,ops
 * </pre>
 */
public class SqlServerAgentPlugin implements HulotaskPlugin {
    record Connection(String name, String url, Properties credentials, Set<String> namespaces) {}
    /** A step (id above 0) or the job outcome (id 0) written by the Agent in its history. */
    private record History(long id, int step, String name, int status, int seconds, String message) {}

    private static final String PREFIX = "connection.";
    private static final int MAX_POLL_SECONDS = 300;
    /** Polls to wait for the outcome row, which the Agent writes just after the job stops. */
    private static final int HISTORY_GRACE = 5;

    private volatile Map<String, Connection> connections = Map.of();

    @Override public String type() { return "sqlserver-agent"; }
    @Override public String label() { return "SQL Server Agent"; }
    @Override public String description() { return "Lance un job SQL Server Agent et attend son résultat."; }

    @Override public void configure(Map<String, String> settings) {
        Map<String, Connection> result = new TreeMap<>();
        for (String key : settings.keySet()) {
            if (!key.matches("connection\\.[A-Za-z0-9_-]+\\.(url|user|password|namespaces)"))
                throw new IllegalArgumentException("Unknown setting: " + key);
            String name = key.substring(PREFIX.length(), key.lastIndexOf('.'));
            if (result.containsKey(name)) continue;
            String base = PREFIX + name + ".", url = settings.getOrDefault(base + "url", "").trim();
            if (!url.startsWith("jdbc:sqlserver://")) throw new IllegalArgumentException(base + "url must start with jdbc:sqlserver://");
            Properties credentials = new Properties();
            for (String property : List.of("user", "password")) {
                String value = settings.get(base + property);
                if (value != null && !value.isBlank()) credentials.setProperty(property, value);
            }
            credentials.setProperty("applicationName", "Hulotask");
            credentials.setProperty("loginTimeout", "15");
            credentials.setProperty("socketTimeout", "60000");
            Set<String> namespaces = new TreeSet<>();
            for (String namespace : settings.getOrDefault(base + "namespaces", "").split(","))
                if (!namespace.isBlank()) namespaces.add(namespace.trim());
            result.put(name, new Connection(name, url, credentials, namespaces));
        }
        connections = result;
    }

    @Override public Map<String, Object> schema() {
        Map<String, Object> connection = new LinkedHashMap<>(Map.of("type", "string", "title", "Connexion SQL Server",
                "description", "Déclarée par un administrateur dans sqlserver-agent.properties"));
        if (!connections.isEmpty()) connection.put("enum", List.copyOf(connections.keySet()));
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("connection", connection);
        properties.put("job", Map.of("type", "string", "title", "Nom du job", "description", "Nom exact du job dans SQL Server Agent"));
        properties.put("step", Map.of("type", "string", "title", "Étape de départ", "description", "Nom de l'étape ; vide pour commencer au début"));
        properties.put("pollSeconds", Map.of("type", "integer", "title", "Intervalle de suivi (s)", "minimum", 1, "maximum", MAX_POLL_SECONDS, "default", 5));
        properties.put("startOnly", Map.of("type", "boolean", "title", "Lancer sans attendre la fin",
                "description", "La tâche réussit dès que le job est lancé, quel que soit son résultat."));
        properties.put("keepRunningOnCancel", Map.of("type", "boolean", "title", "Ne pas arrêter le job à l'annulation",
                "description", "Par défaut, annuler la tâche ou dépasser son timeout arrête aussi le job."));
        return Map.of("type", "object", "required", List.of("connection", "job"), "properties", properties);
    }

    @Override public void validate(Map<String, Object> params) {
        String connection = String.valueOf(params.get("connection"));
        if (!connection.contains("${")) connection(connection);
        String poll = String.valueOf(params.getOrDefault("pollSeconds", "5"));
        if (!poll.contains("${")) pollSeconds(poll);
    }

    @Override public PluginResult execute(PluginContext context) throws Exception {
        Connection target = connection(context.param("connection", ""));
        if (!target.namespaces().isEmpty() && !target.namespaces().contains(context.namespace()))
            throw new IllegalStateException("Connection " + target.name() + " is not available in namespace " + context.namespace());
        String job = context.param("job", ""), step = context.param("step", null);
        int poll = pollSeconds(context.param("pollSeconds", "5"));
        boolean startOnly = flag(context, "startOnly"), keepRunning = flag(context, "keepRunningOnCancel");

        Timestamp requested;
        String jobId;
        long last;
        try (java.sql.Connection sql = open(target)) {
            jobId = jobId(sql, job);
            last = lastHistory(sql, jobId);
            requested = now(sql);
            start(sql, jobId, step);
        }
        context.log("Job \"" + job + "\" started on " + target.name());
        if (startOnly) return PluginResult.success("Job started: " + job);

        try {
            return follow(context, target, job, jobId, requested, last, poll);
        } catch (Exception e) {
            // Interruption can surface as a SQLException: the driver's socket is closed by the interrupt.
            boolean interrupted = Thread.interrupted() || e instanceof InterruptedException;
            if (!interrupted) throw e;
            if (keepRunning) context.log("Task stopped; the job keeps running on " + target.name());
            else stop(context, target, jobId);
            throw e instanceof InterruptedException ? e : new InterruptedException("Interrupted");
        }
    }

    private PluginResult follow(PluginContext context, Connection target, String job, String jobId, Timestamp requested, long last, int poll) throws Exception {
        int errors = 0, grace = 0;
        while (true) {
            Thread.sleep(poll * 1000L);
            try (java.sql.Connection sql = open(target)) {
                // Read the state before the history: a job seen as finished has then written all its steps.
                boolean finished = finished(sql, jobId, requested);
                for (History row : history(sql, jobId, last)) {
                    last = row.id();
                    if (row.step() > 0) {
                        context.log("[" + row.step() + "] " + row.name() + ": " + status(row.status()) + " in " + row.seconds() + " s\n    " + row.message());
                        continue;
                    }
                    context.log(row.message());
                    String summary = "Job " + job + ": " + status(row.status()) + " in " + row.seconds() + " s\n" + row.message();
                    return row.status() == 1 ? PluginResult.success(summary) : PluginResult.failure(1, summary);
                }
                if (finished && ++grace > HISTORY_GRACE)
                    throw new IllegalStateException("The job has stopped but its outcome is missing from the Agent history; check the history retention of the server");
                errors = 0;
            } catch (SQLException e) {
                // A short network or server interruption must not lose track of a running job.
                if (Thread.currentThread().isInterrupted() || ++errors >= 5) throw e;
                context.log("Connection problem, retrying: " + e.getMessage());
            }
        }
    }

    private static void stop(PluginContext context, Connection target, String jobId) {
        try (java.sql.Connection sql = open(target); CallableStatement call = sql.prepareCall("{call msdb.dbo.sp_stop_job(@job_id = ?)}")) {
            call.setString(1, jobId);
            call.execute();
            context.log("Stop requested for the job on " + target.name());
        } catch (SQLException e) {
            context.log("The job could not be stopped on " + target.name() + ": " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ SQL (msdb)

    private static java.sql.Connection open(Connection target) throws SQLException {
        java.sql.Connection sql = new SQLServerDriver().connect(target.url(), target.credentials());
        if (sql == null) throw new SQLException("Invalid URL for connection " + target.name());
        return sql;
    }

    private static String jobId(java.sql.Connection sql, String job) throws SQLException {
        try (PreparedStatement query = prepare(sql, "select convert(varchar(36), job_id) from msdb.dbo.sysjobs_view where name = ?")) {
            query.setString(1, job);
            try (ResultSet rows = query.executeQuery()) {
                if (!rows.next()) throw new IllegalStateException("Unknown SQL Server Agent job, or not visible to this login: " + job);
                return rows.getString(1);
            }
        }
    }

    private static Timestamp now(java.sql.Connection sql) throws SQLException {
        try (Statement query = sql.createStatement(); ResultSet rows = query.executeQuery("select getdate()")) {
            rows.next();
            return rows.getTimestamp(1);
        }
    }

    private static long lastHistory(java.sql.Connection sql, String jobId) throws SQLException {
        try (PreparedStatement query = prepare(sql, "select coalesce(max(instance_id), 0) from msdb.dbo.sysjobhistory where job_id = ?")) {
            query.setString(1, jobId);
            try (ResultSet rows = query.executeQuery()) { rows.next(); return rows.getLong(1); }
        }
    }

    /** Fails if the Agent is stopped or the job is already running. */
    private static void start(java.sql.Connection sql, String jobId, String step) throws SQLException {
        String call = step == null ? "{call msdb.dbo.sp_start_job(@job_id = ?)}" : "{call msdb.dbo.sp_start_job(@job_id = ?, @step_name = ?)}";
        try (CallableStatement start = sql.prepareCall(call)) {
            start.setString(1, jobId);
            if (step != null) start.setString(2, step);
            start.setQueryTimeout(30);
            start.execute();
        }
    }

    private static boolean finished(java.sql.Connection sql, String jobId, Timestamp requested) throws SQLException {
        try (PreparedStatement query = prepare(sql, "select top 1 run_requested_date, stop_execution_date from msdb.dbo.sysjobactivity "
                + "where job_id = ? and run_requested_date is not null order by session_id desc, run_requested_date desc")) {
            query.setString(1, jobId);
            try (ResultSet rows = query.executeQuery()) {
                return rows.next() && !rows.getTimestamp(1).before(requested) && rows.getTimestamp(2) != null;
            }
        }
    }

    private static List<History> history(java.sql.Connection sql, String jobId, long after) throws SQLException {
        List<History> result = new ArrayList<>();
        try (PreparedStatement query = prepare(sql, "select instance_id, step_id, step_name, run_status, run_duration, message "
                + "from msdb.dbo.sysjobhistory where job_id = ? and instance_id > ? order by instance_id")) {
            query.setString(1, jobId);
            query.setLong(2, after);
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) result.add(new History(rows.getLong(1), rows.getInt(2), rows.getString(3), rows.getInt(4), seconds(rows.getInt(5)), rows.getString(6)));
            }
        }
        return result;
    }

    private static PreparedStatement prepare(java.sql.Connection sql, String query) throws SQLException {
        PreparedStatement statement = sql.prepareStatement(query);
        statement.setQueryTimeout(30);
        return statement;
    }

    // ------------------------------------------------------------------ helpers

    private Connection connection(String name) {
        Connection connection = connections.get(name);
        if (connection == null) throw new IllegalArgumentException("Unknown SQL Server connection: " + name + ". Declare it in sqlserver-agent.properties.");
        return connection;
    }

    private static int pollSeconds(String value) {
        try {
            int seconds = Integer.parseInt(value);
            if (seconds >= 1 && seconds <= MAX_POLL_SECONDS) return seconds;
        } catch (NumberFormatException ignored) { }
        throw new IllegalArgumentException("pollSeconds must be between 1 and " + MAX_POLL_SECONDS);
    }

    private static boolean flag(PluginContext context, String name) { return Boolean.parseBoolean(context.param(name, "false")); }

    /** The Agent stores durations as HHMMSS. */
    static int seconds(int duration) { return duration / 10000 * 3600 + duration / 100 % 100 * 60 + duration % 100; }

    static String status(int status) {
        return switch (status) {
            case 0 -> "failed";
            case 1 -> "succeeded";
            case 2 -> "retrying";
            case 3 -> "cancelled";
            default -> "in progress";
        };
    }
}
