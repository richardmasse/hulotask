package io.hulotask.server.engine;

import io.hulotask.server.execution.Execution;
import io.hulotask.server.execution.ExecutionRepository;
import io.hulotask.server.execution.TaskLog;
import io.hulotask.server.execution.TaskLogRepository;
import io.hulotask.server.execution.TaskRun;
import io.hulotask.server.execution.TaskRunRepository;
import io.hulotask.server.execution.TaskStatus;
import io.hulotask.server.workflow.Definitions;
import io.hulotask.server.workflow.Flow;
import io.hulotask.server.workflow.Workflow;
import io.hulotask.server.workflow.WorkflowRepository;
import java.time.*;
import java.util.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Entry point for workflow definitions and executions. Execution itself is event-driven: see
 * {@link Coordinator}, {@code TaskQueue}, {@code Dispatcher} and the agents. Nothing here is
 * synchronized: concurrency is handled by row locks and unique constraints in the database.
 */
@Service
public class Engine {
    private static final int MAX_LOG_VIEW = 400_000;

    public final WorkflowRepository workflows;
    public final ExecutionRepository executions;
    public final TaskRunRepository tasks;
    public final TaskLogRepository logs;
    public final Definitions definitions;
    public final Coordinator coordinator;
    private final Tx tx;

    public Engine(WorkflowRepository workflows, ExecutionRepository executions, TaskRunRepository tasks, TaskLogRepository logs,
                  Definitions definitions, Coordinator coordinator, Tx tx) {
        this.workflows = workflows; this.executions = executions; this.tasks = tasks; this.logs = logs;
        this.definitions = definitions; this.coordinator = coordinator; this.tx = tx;
    }

    // ------------------------------------------------------------------ definitions

    public Workflow save(String source) { return save(source, null); }

    /** Saves a workflow; {@code layout} (designer positions, JSON) is kept when null. */
    public Workflow save(String source, String layout) {
        Flow flow = definitions.parse(source);
        if (layout != null && layout.length() > 100000) throw new IllegalArgumentException("Layout limited to 100 KB");
        String yaml = definitions.seal(definitions.withId(source, flow.id()), flow.ns());
        return tx.call(() -> {
            Workflow workflow = workflows.findById(flow.key()).orElseGet(Workflow::new);
            workflow.id = flow.key();
            workflow.namespace = flow.ns();
            workflow.name = flow.name();
            workflow.description = flow.description();
            workflow.yaml = yaml;
            workflow.updatedAt = Instant.now();
            if (layout != null) workflow.layout = layout;
            workflow.nextFire = next(flow.cron(), Instant.now());
            return workflows.save(workflow);
        });
    }

    // ------------------------------------------------------------------ executions

    public Execution start(String id, Map<String, String> supplied, String trigger) {
        Workflow workflow = workflow(id);
        Flow flow = definitions.parse(workflow.yaml);
        if ("EVENT".equals(trigger) && flow.eventWindowStart() != null) {
            LocalTime now = LocalTime.now(ZoneOffset.UTC), start = LocalTime.parse(flow.eventWindowStart()), end = LocalTime.parse(flow.eventWindowEnd());
            boolean allowed = start.isBefore(end) ? !now.isBefore(start) && now.isBefore(end) : !now.isBefore(start) || now.isBefore(end);
            if (!allowed) throw new ResponseStatusException(HttpStatus.CONFLICT, "Outside event listening window (UTC)");
        }
        return tx.call(() -> coordinator.create(workflow.id, flow, supplied, trigger));
    }

    /**
     * Queues one scheduled occurrence. The occurrence key is unique in the database, so concurrent
     * schedulers (threads or server instances) can never queue the same slot twice.
     */
    public Optional<Execution> enqueueOccurrence(String workflowId, Map<String, String> inputs, String trigger,
                                                 String scheduleId, Instant slot, String occurrenceKey) {
        if (occurrenceKey != null && executions.existsByOccurrenceKey(occurrenceKey)) return Optional.empty();
        Workflow workflow = workflow(workflowId);
        Flow flow = definitions.parse(workflow.yaml);
        try {
            return Optional.of(tx.call(() -> {
                Execution run = coordinator.create(workflow.id, flow, inputs, trigger);
                run.scheduleId = scheduleId;
                run.scheduledFor = slot;
                run.occurrenceKey = occurrenceKey;
                return run;
            }));
        } catch (DataIntegrityViolationException duplicate) {
            return Optional.empty();
        }
    }

    public Execution replay(String id) {
        Execution old = get(id);
        Flow flow = definitions.compile(old.definition, old.definitionHash);
        return tx.call(() -> coordinator.create(old.workflowId, flow, coordinator.inputs(old), "REPLAY"));
    }

    public Execution get(String id) {
        return executions.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Execution not found"));
    }

    public Execution cancel(String id) { return coordinator.cancel(id); }

    public List<Execution> backfill(String id, Instant from, Instant to) {
        if (!from.isBefore(to) || Duration.between(from, to).toDays() > 366)
            throw new IllegalArgumentException("Backfill range must be ordered and at most 366 days");
        Flow flow = definitions.parse(workflow(id).yaml);
        if (flow.cron() == null) throw new IllegalArgumentException("Backfills require a cron schedule");
        List<Instant> slots = new ArrayList<>();
        Instant slot = next(flow.cron(), from.minusSeconds(1));
        while (slot != null && !slot.isAfter(to)) {
            slots.add(slot);
            if (slots.size() > 100) throw new IllegalArgumentException("Backfill limited to 100 occurrences; choose a smaller range");
            slot = next(flow.cron(), slot);
        }
        List<Execution> result = new ArrayList<>();
        for (Instant time : slots) {
            if (executions.existsByWorkflowIdAndScheduledFor(id, time)) continue;
            enqueueOccurrence(id, Map.of("scheduledAt", time.toString()), "BACKFILL", null, time, cronKey(id, time)).ifPresent(result::add);
        }
        return result;
    }

    public static String cronKey(String workflowId, Instant slot) { return workflowId + "|cron|" + slot; }

    // ------------------------------------------------------------------ task views

    public record TaskView(String id, String taskId, String type, String job, String workerGroup, TaskStatus status, int attempt,
                           int iteration, Integer exitCode, Instant readyAt, Instant startedAt, Instant finishedAt, String workerId,
                           String childExecutionId, String output, String error, String logs) {}

    /** Task runs with their logs, assembled from the append-only log table (tail kept if very large). */
    public List<TaskView> taskViews(String executionId) {
        List<TaskRun> runs = tasks.findByExecutionIdOrderByPositionAsc(executionId);
        if (runs.isEmpty()) return List.of();
        Map<String, StringBuilder> text = new HashMap<>();
        for (TaskLog entry : logs.findByTaskRunIdInOrderByIdAsc(runs.stream().map(r -> r.id).toList()))
            text.computeIfAbsent(entry.taskRunId, k -> new StringBuilder()).append(entry.chunk);
        return runs.stream().map(r -> {
            StringBuilder log = text.getOrDefault(r.id, new StringBuilder());
            String logs = log.length() > MAX_LOG_VIEW ? "[…]\n" + log.substring(log.length() - MAX_LOG_VIEW) : log.toString();
            return new TaskView(r.id, r.taskId, r.type, r.job, r.workerGroup, r.status, r.attempt, r.iteration, r.exitCode, r.readyAt,
                    r.startedAt, r.finishedAt, r.workerId, r.childExecutionId, r.output, r.error, logs);
        }).toList();
    }

    // ------------------------------------------------------------------ helpers

    public Workflow workflow(String id) {
        return workflows.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Workflow not found"));
    }

    public static Instant next(String cron, Instant after) {
        if (cron == null) return null;
        ZonedDateTime next = CronExpression.parse(cron).next(after.atZone(ZoneOffset.UTC));
        return next == null ? null : next.toInstant();
    }
}
