package io.hulotask.server.engine;

import io.hulotask.protocol.AgentProtocol.Assignment;
import io.hulotask.protocol.AgentProtocol.Outcome;
import io.hulotask.server.agent.JobDefinitionRepository;
import io.hulotask.server.execution.Execution;
import io.hulotask.server.execution.ExecutionRepository;
import io.hulotask.server.execution.ExecutionStatus;
import io.hulotask.server.execution.TaskLog;
import io.hulotask.server.execution.TaskLogRepository;
import io.hulotask.server.execution.TaskRun;
import io.hulotask.server.execution.TaskRunRepository;
import io.hulotask.server.execution.TaskStatus;
import io.hulotask.server.workflow.Definitions;
import io.hulotask.server.workflow.Expressions;
import io.hulotask.server.workflow.Flow;
import jakarta.persistence.EntityManager;
import java.sql.Connection;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;
import org.springframework.stereotype.Service;

/**
 * The durable task queue. Workers claim READY tasks with {@code SELECT … FOR UPDATE SKIP LOCKED}
 * (PostgreSQL), so any number of workers and server instances can claim concurrently without
 * blocking each other or claiming the same task twice. A claim is a lease that the worker renews by
 * heartbeat; an expired lease is failed (and retried) by the {@link Reaper}.
 */
@Service
public class TaskQueue {
    /** A claimed attempt: the protocol message plus, for the built-in agent, the full task definition. */
    public record Claim(Assignment assignment, Flow.Task task) {}

    private record Meta(String executionId, String workflowId) {}

    private final EntityManager entities;
    private final ExecutionRepository executions;
    private final TaskRunRepository tasks;
    private final TaskLogRepository logs;
    private final JobDefinitionRepository jobs;
    private final Coordinator coordinator;
    private final Tx tx;
    private final AfterCommit after;
    private final EventBus events;
    private final String claimSql;
    private final Map<String, Meta> meta = new ConcurrentHashMap<>();

    public TaskQueue(EntityManager entities, ExecutionRepository executions, TaskRunRepository tasks, TaskLogRepository logs,
                     JobDefinitionRepository jobs, Coordinator coordinator, Tx tx, AfterCommit after, EventBus events,
                     DataSource dataSource) {
        this.entities = entities; this.executions = executions; this.tasks = tasks; this.logs = logs; this.jobs = jobs;
        this.coordinator = coordinator; this.tx = tx; this.after = after; this.events = events;
        String lock = "FOR UPDATE";
        try (Connection connection = dataSource.getConnection()) {
            if (connection.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT).contains("postgres")) lock = "FOR UPDATE SKIP LOCKED";
        } catch (Exception ignored) { }
        claimSql = "SELECT * FROM task_run WHERE status = 'READY' AND worker_group = :grp AND ready_at <= :now "
                 + "ORDER BY ready_at, id LIMIT :lim " + lock;
    }

    /** Claims up to {@code max} ready tasks of a worker group and leases them to {@code workerId}. */
    @SuppressWarnings("unchecked")
    public List<Claim> claim(String group, String workerId, int max, int leaseSeconds) {
        if (max <= 0) return List.of();
        return tx.call(() -> {
            Instant now = Instant.now();
            List<TaskRun> rows = entities.createNativeQuery(claimSql, TaskRun.class)
                    .setParameter("grp", group).setParameter("now", now).setParameter("lim", max).getResultList();
            List<Claim> claims = new ArrayList<>();
            Map<String, Execution> runs = new HashMap<>();
            Map<String, Long> jobLoad = new HashMap<>();
            for (TaskRun state : rows) {
                Execution run = runs.computeIfAbsent(state.executionId, id -> executions.findById(id).orElse(null));
                if (run == null || run.status != ExecutionStatus.RUNNING) continue;
                if (state.job != null && !jobHasCapacity(state.job, jobLoad)) continue;
                Flow.Task task = coordinator.flow(run).task(state.taskId).orElseThrow();
                state.status = TaskStatus.RUNNING;
                state.workerId = workerId;
                state.claimedAt = now;
                state.leaseUntil = now.plusSeconds(leaseSeconds);
                if (state.iteration == 0) state.startedAt = now;
                meta.put(state.id, new Meta(run.id, run.workflowId));
                Assignment assignment;
                try {
                    assignment = assignment(run, state, task);
                } catch (Expressions.ExpressionException e) {
                    // A parameter that cannot be computed fails the attempt (and is retried like any failure).
                    String id = state.id;
                    int attempt = state.attempt, iteration = state.iteration;
                    after.async(() -> coordinator.complete(id, workerId, attempt, iteration, Outcome.FAILED, null, null, e.getMessage()));
                    continue;
                }
                claims.add(new Claim(assignment, task));
                EventBus.Event event = EventBus.Event.task(run.workflowId, run.id, state.id, state.taskId, state.status.name(), state.attempt);
                after.now(() -> events.publish(event));
            }
            return claims;
        });
    }

    private boolean jobHasCapacity(String job, Map<String, Long> load) {
        Integer limit = jobs.findById(job).map(j -> j.concurrency).orElse(null);
        if (limit == null || limit <= 0) return true;
        long running = load.computeIfAbsent(job, tasks::countRunningJob);
        if (running >= limit) return false;
        load.put(job, running + 1);
        return true;
    }

    private Assignment assignment(Execution run, TaskRun state, Flow.Task task) {
        Map<String, String> inputs = new HashMap<>(coordinator.inputs(run));
        String item = task.forEach() == null ? null : task.forEach().get(state.iteration);
        if (item != null) inputs.put("item", item);
        @SuppressWarnings("unchecked")
        Map<String, Object> params = task.params() == null ? Map.of()
                : (Map<String, Object>) Definitions.interpolate(task.params(), inputs, item, run.id);
        return new Assignment(state.id, run.id, run.workflowId, state.taskId, task.type(), task.job(), state.attempt,
                state.iteration, item, task.timeout(), params, inputs);
    }

    /** Renews the leases of the tasks a worker still runs and returns those it must stop. */
    public List<String> heartbeat(String workerId, Collection<String> running, int leaseSeconds) {
        if (running.isEmpty()) return List.of();
        return tx.call(() -> {
            tasks.extendLeases(running, workerId, Instant.now().plusSeconds(leaseSeconds));
            return tasks.findToStop(running, workerId);
        });
    }

    /** Appends a log chunk. Never touches the task run row, so logging never conflicts with transitions. */
    public void appendLog(String taskRunId, int attempt, String chunk) {
        if (chunk == null || chunk.isEmpty()) return;
        TaskLog entry = new TaskLog();
        entry.taskRunId = taskRunId;
        entry.attempt = attempt;
        entry.chunk = chunk.length() > 65536 ? chunk.substring(0, 65536) : chunk;
        logs.save(entry);
        Meta known = meta.computeIfAbsent(taskRunId, id -> tasks.findById(id)
                .flatMap(t -> executions.findById(t.executionId)).map(e -> new Meta(e.id, e.workflowId)).orElse(null));
        if (known != null) events.publish(EventBus.Event.log(known.workflowId(), known.executionId(), taskRunId, attempt, entry.chunk));
    }

    /** Forgets cached routing data of a finished attempt. */
    public void release(String taskRunId) { meta.remove(taskRunId); }
}
