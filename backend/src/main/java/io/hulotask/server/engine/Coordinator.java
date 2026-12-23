package io.hulotask.server.engine;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.hulotask.protocol.AgentProtocol.Outcome;
import io.hulotask.server.execution.Execution;
import io.hulotask.server.execution.ExecutionRepository;
import io.hulotask.server.execution.ExecutionStatus;
import io.hulotask.server.execution.TaskLog;
import io.hulotask.server.execution.TaskLogRepository;
import io.hulotask.server.execution.TaskRun;
import io.hulotask.server.execution.TaskRunRepository;
import io.hulotask.server.execution.TaskStatus;
import io.hulotask.server.namespace.Namespaces;
import io.hulotask.server.workflow.Definitions;
import io.hulotask.server.workflow.Expressions;
import io.hulotask.server.workflow.Flow;
import io.hulotask.server.workflow.Workflow;
import io.hulotask.server.workflow.WorkflowRepository;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * The execution state machine. Every transition runs in its own transaction holding a lock on exactly
 * one execution row, so transitions of one execution are serialized across threads and server
 * instances while different executions progress in parallel. No thread ever waits for a task.
 *
 * <p>A task becomes READY as soon as its dependencies are settled (or one of them, with {@code startWhen: any}); workers claim READY tasks from
 * {@link TaskQueue} and report back through {@link #complete}. Cross-execution effects (starting or
 * finishing a subflow) are deferred until commit.</p>
 */
@Service
public class Coordinator {
    public static final String BUILTIN_GROUP = "default";
    public static final String SUBFLOW_GROUP = "__subflow";
    public static final String DISPATCH = "__dispatch";
    public static final int MAX_OUTPUT = 90000;

    private final ExecutionRepository executions;
    private final TaskRunRepository tasks;
    private final TaskLogRepository logs;
    private final WorkflowRepository workflows;
    private final Definitions definitions;
    private final EntityManager entities;
    private final Tx tx;
    private final AfterCommit after;
    private final Signals signals;
    private final EventBus events;
    private final ObjectMapper json;

    public Coordinator(ExecutionRepository executions, TaskRunRepository tasks, TaskLogRepository logs, WorkflowRepository workflows,
                       Definitions definitions, EntityManager entities, Tx tx, AfterCommit after, Signals signals, EventBus events,
                       ObjectMapper json) {
        this.executions = executions; this.tasks = tasks; this.logs = logs; this.workflows = workflows; this.definitions = definitions;
        this.entities = entities; this.tx = tx; this.after = after; this.signals = signals; this.events = events; this.json = json;
    }

    // ------------------------------------------------------------------ creation

    /** Builds and persists a QUEUED execution from a validated flow. Must run inside a transaction. */
    public Execution create(String workflowId, Flow flow, Map<String, String> supplied, String trigger) {
        Map<String, String> inputs = new HashMap<>(flow.inputs() == null ? Map.of() : flow.inputs());
        if (supplied != null) inputs.putAll(supplied);
        if (inputs.size() > 100 || inputs.entrySet().stream().anyMatch(e -> e.getValue() == null || !e.getKey().matches("[a-zA-Z0-9_]{1,80}") || e.getValue().length() > 10000))
            throw new IllegalArgumentException("Inputs must have valid names and string values, at most 100 inputs / 10 KB per value");
        Execution run = new Execution();
        run.workflowId = workflowId;
        run.namespace = Namespaces.of(workflowId);
        run.definition = definitions.snapshot(flow);
        run.definitionHash = Definitions.hash(run.definition);
        run.concurrencyLimit = flow.concurrency();
        run.triggerType = trigger;
        try { run.parameters = json.writeValueAsString(inputs); } catch (Exception e) { throw new IllegalArgumentException(e.getMessage()); }
        entities.persist(run);
        after.now(() -> {
            events.publish(EventBus.Event.execution(run.workflowId, run.id, run.status.name()));
            signals.signal(DISPATCH);
        });
        return run;
    }

    // ------------------------------------------------------------------ transitions

    /** QUEUED → RUNNING: creates the task runs and releases the tasks without dependencies. Idempotent. */
    public void start(String executionId) {
        tx.run(() -> {
            Execution run = executions.lockById(executionId).orElse(null);
            if (run == null || run.status != ExecutionStatus.QUEUED) return;
            Flow flow = flow(run);
            run.status = ExecutionStatus.RUNNING;
            run.startedAt = Instant.now();
            Map<String, TaskRun> runs = new LinkedHashMap<>();
            int position = 0;
            for (Flow.Task task : flow.tasks()) {
                TaskRun state = new TaskRun();
                state.executionId = run.id;
                state.taskId = task.id();
                state.position = position++;
                state.type = task.type();
                state.job = task.job();
                state.timeoutSeconds = task.timeout();
                state.workerGroup = "subflow".equals(task.type()) ? SUBFLOW_GROUP : "job".equals(task.type()) ? task.workerGroup() : BUILTIN_GROUP;
                entities.persist(state);
                runs.put(task.id(), state);
            }
            publish(run);
            advance(run, flow, runs);
        });
    }

    /** A worker reports the end of an attempt (or of one forEach iteration). Stale reports are ignored. */
    public void complete(String taskRunId, String workerId, int attempt, int iteration, Outcome outcome,
                         Integer exitCode, String output, String error) {
        String executionId = tasks.findExecutionId(taskRunId).orElse(null);
        if (executionId == null) return;
        tx.run(() -> {
            Execution run = executions.lockById(executionId).orElseThrow();
            TaskRun state = tasks.findById(taskRunId).orElse(null);
            if (state == null || state.status != TaskStatus.RUNNING || state.attempt != attempt || state.iteration != iteration) return;
            if (workerId != null && !workerId.equals(state.workerId)) return;
            settle(run, state, outcome, exitCode, output, error);
        });
    }

    /** Fails an attempt whose worker stopped renewing its lease (crash, network partition). */
    public void expire(String taskRunId) {
        String executionId = tasks.findExecutionId(taskRunId).orElse(null);
        if (executionId == null) return;
        tx.run(() -> {
            Execution run = executions.lockById(executionId).orElseThrow();
            TaskRun state = tasks.findById(taskRunId).orElse(null);
            if (state == null || state.status != TaskStatus.RUNNING || state.leaseUntil == null || state.leaseUntil.isAfter(Instant.now())) return;
            settle(run, state, Outcome.FAILED, null, null, "Worker lost: lease expired (worker " + state.workerId + ")");
        });
    }

    /** Fails an attempt that outlived its timeout without a report; the worker is told to stop on its next heartbeat. */
    public void timeout(String taskRunId) {
        String executionId = tasks.findExecutionId(taskRunId).orElse(null);
        if (executionId == null) return;
        tx.run(() -> {
            Execution run = executions.lockById(executionId).orElseThrow();
            TaskRun state = tasks.findById(taskRunId).orElse(null);
            if (state == null || state.status != TaskStatus.RUNNING) return;
            if ("subflow".equals(state.type)) {
                state.status = TaskStatus.FAILED;
                state.error = "Subflow exceeded " + state.timeoutSeconds + " seconds";
                state.finishedAt = Instant.now();
                log(state, state.error + "\n");
                String child = state.childExecutionId;
                if (child != null) after.async(() -> cancel(child));
                publish(run, state);
                if (run.status == ExecutionStatus.RUNNING) advance(run, flow(run), runs(run));
                return;
            }
            state.cancelRequested = true;
            settle(run, state, Outcome.FAILED, null, null, "Task exceeded " + state.timeoutSeconds + " seconds (no report from worker)");
        });
    }

    /** A subflow finished: settle the parent task that was waiting for it. Idempotent. */
    public void subflowFinished(String parentTaskRunId) {
        String executionId = tasks.findExecutionId(parentTaskRunId).orElse(null);
        if (executionId == null) return;
        tx.run(() -> {
            Execution parent = executions.lockById(executionId).orElseThrow();
            TaskRun state = tasks.findById(parentTaskRunId).orElse(null);
            if (state == null || state.status != TaskStatus.RUNNING || state.childExecutionId == null) return;
            Execution child = executions.findById(state.childExecutionId).orElse(null);
            if (child != null && child.status.active()) return;
            String childStatus = child == null ? "DELETED" : child.status.name();
            state.status = child != null && child.status == ExecutionStatus.SUCCESS ? TaskStatus.SUCCESS
                    : parent.status == ExecutionStatus.CANCELLED ? TaskStatus.CANCELLED : TaskStatus.FAILED;
            state.finishedAt = Instant.now();
            if (state.status == TaskStatus.FAILED) state.error = "Child execution " + childStatus;
            log(state, "Child execution: " + state.childExecutionId + "\nStatus: " + childStatus + "\n");
            publish(parent, state);
            if (parent.status == ExecutionStatus.RUNNING) advance(parent, flow(parent), runs(parent));
        });
    }

    /** Cancels an execution, its waiting tasks and its subflows; running workers are told to stop. */
    public Execution cancel(String executionId) {
        return tx.call(() -> {
            Execution run = executions.lockById(executionId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Execution not found"));
            if (!run.status.active()) return run;
            run.status = ExecutionStatus.CANCELLED;
            run.finishedAt = Instant.now();
            run.error = "Cancelled";
            for (TaskRun state : tasks.findByExecutionIdOrderByPositionAsc(run.id)) {
                if (state.status == TaskStatus.PENDING || state.status == TaskStatus.READY) {
                    state.status = TaskStatus.CANCELLED;
                    state.finishedAt = Instant.now();
                    publish(run, state);
                } else if (state.status == TaskStatus.RUNNING && "subflow".equals(state.type)) {
                    state.status = TaskStatus.CANCELLED;
                    state.finishedAt = Instant.now();
                    String child = state.childExecutionId;
                    if (child != null) after.async(() -> cancel(child));
                    publish(run, state);
                } else if (state.status == TaskStatus.RUNNING) {
                    state.cancelRequested = true;
                }
            }
            finished(run);
            return run;
        });
    }

    /** Safety net: completes executions whose tasks all settled (e.g. after a crash between two transitions). */
    public void finalizeIfDone(String executionId) {
        tx.run(() -> {
            Execution run = executions.lockById(executionId).orElse(null);
            if (run != null && run.status == ExecutionStatus.RUNNING) advance(run, flow(run), runs(run));
        });
    }

    // ------------------------------------------------------------------ internals

    private void settle(Execution run, TaskRun state, Outcome outcome, Integer exitCode, String output, String error) {
        Flow flow = flow(run);
        Flow.Task task = flow.task(state.taskId).orElseThrow();
        Instant now = Instant.now();
        state.exitCode = exitCode;
        state.workerId = null;
        state.leaseUntil = null;
        if (output != null && !output.isEmpty() && state.output.length() < MAX_OUTPUT)
            state.output = cap(state.output + output, MAX_OUTPUT);
        if (error != null) {
            state.error = cap(error, 1900);
            log(state, "\n" + error + "\n");
        }
        if (!run.status.active()) {
            state.status = TaskStatus.CANCELLED;
            state.finishedAt = now;
        } else if (outcome == Outcome.SUCCESS) {
            if (task.forEach() != null && state.iteration + 1 < task.forEach().size()) {
                state.iteration++;
                ready(state, now);
            } else {
                state.status = TaskStatus.SUCCESS;
                state.finishedAt = now;
            }
        } else if (state.attempt <= task.retryCount()) {
            state.attempt++;
            state.iteration = 0;
            state.output = "";
            state.cancelRequested = false;
            ready(state, now.plusSeconds(task.retryDelay()));
            log(state, "\n── retry: attempt " + state.attempt + " in " + task.retryDelay() + "s ──\n");
        } else {
            state.status = TaskStatus.FAILED;
            state.finishedAt = now;
        }
        publish(run, state);
        if (state.status.terminal() && run.status == ExecutionStatus.RUNNING) advance(run, flow, runs(run));
    }

    private void ready(TaskRun state, Instant at) {
        state.status = TaskStatus.READY;
        state.readyAt = at;
        String group = state.workerGroup;
        after.now(() -> signals.signal(group));
    }

    /** Releases every PENDING task whose dependencies are settled, cascading skips, then completes the execution. */
    private void advance(Execution run, Flow flow, Map<String, TaskRun> runs) {
        Map<String, String> inputs = inputs(run);
        boolean changed;
        do {
            changed = false;
            for (Flow.Task task : flow.tasks()) {
                TaskRun state = runs.get(task.id());
                if (state == null || state.status != TaskStatus.PENDING) continue;
                Boolean start = starts(task, flow, runs);
                if (start == null) continue;
                changed = true;
                String conditionError = null;
                boolean holds = true;
                if (start) {
                    try { holds = Expressions.test(task.condition(), inputs, run.id); }
                    catch (Expressions.ExpressionException e) { conditionError = e.getMessage(); }
                }
                if (conditionError != null) {
                    state.status = TaskStatus.FAILED;
                    state.error = cap(conditionError, 1900);
                    state.finishedAt = Instant.now();
                    log(state, conditionError + "\n");
                } else if (!start || !holds) {
                    state.status = TaskStatus.SKIPPED;
                    state.finishedAt = Instant.now();
                } else if ("subflow".equals(task.type())) {
                    launchSubflow(run, task, state, inputs);
                } else {
                    state.attempt = 1;
                    state.iteration = 0;
                    ready(state, Instant.now());
                }
                publish(run, state);
            }
        } while (changed);
        if (runs.values().stream().allMatch(s -> s.status.terminal())) {
            Optional<TaskRun> failure = runs.values().stream().filter(s -> unhandledFailure(s, flow, runs)).findFirst();
            run.status = failure.isPresent() ? ExecutionStatus.FAILED : ExecutionStatus.SUCCESS;
            run.error = failure.map(s -> cap("Task " + s.taskId + " " + s.status.name().toLowerCase(Locale.ROOT)
                    + (s.error == null ? "" : ": " + s.error), 1900)).orElse(null);
            run.finishedAt = Instant.now();
            finished(run);
        }
    }

    /** Whether a pending task starts (true), can no longer start (false) or must wait (null). */
    private Boolean starts(Flow.Task task, Flow flow, Map<String, TaskRun> runs) {
        boolean any = task.startsOnAny() && !task.dependencyList().isEmpty();
        boolean waiting = false, all = true;
        for (Flow.Dependency dependency : task.dependencyList()) {
            TaskRun upstream = runs.get(dependency.task());
            if (!upstream.status.terminal()) { waiting = true; continue; }
            boolean satisfied = satisfied(dependency, upstream, flow);
            // A skipped task never ran: it is not the first one to finish.
            if (any && satisfied && upstream.status != TaskStatus.SKIPPED) return true;
            all &= satisfied;
        }
        return waiting ? null : !any && all;
    }

    private boolean satisfied(Flow.Dependency dependency, TaskRun upstream, Flow flow) {
        return switch (dependency.when()) {
            case "failure" -> upstream.status == TaskStatus.FAILED;
            case "always" -> true;
            default -> upstream.status == TaskStatus.SUCCESS
                    || (upstream.status == TaskStatus.FAILED && flow.task(upstream.taskId).map(Flow.Task::tolerated).orElse(false));
        };
    }

    /** A failure fails the execution unless it is tolerated or handled by a failure/always branch that ran. */
    private boolean unhandledFailure(TaskRun state, Flow flow, Map<String, TaskRun> runs) {
        if (state.status == TaskStatus.CANCELLED || state.status == TaskStatus.INTERRUPTED) return true;
        if (state.status != TaskStatus.FAILED) return false;
        if (flow.task(state.taskId).map(Flow.Task::tolerated).orElse(false)) return false;
        return flow.tasks().stream().noneMatch(task -> task.dependencyList().stream()
                .anyMatch(d -> d.task().equals(state.taskId) && !"success".equals(d.when()))
                && runs.get(task.id()).status != TaskStatus.SKIPPED);
    }

    private void launchSubflow(Execution parent, Flow.Task task, TaskRun state, Map<String, String> inputs) {
        Instant now = Instant.now();
        state.status = TaskStatus.RUNNING;
        state.attempt = 1;
        state.startedAt = now;
        state.claimedAt = now;
        try {
            if (parent.depth >= 8) throw new IllegalArgumentException("Maximum subflow depth is 8");
            Workflow workflow = workflows.findById(task.workflow())
                    .orElseThrow(() -> new IllegalArgumentException("Unknown workflow: " + task.workflow()));
            Execution child = create(workflow.id, definitions.parse(workflow.yaml), inputs, "SUBFLOW");
            child.parentExecutionId = parent.id;
            child.parentTaskRunId = state.id;
            child.depth = parent.depth + 1;
            state.childExecutionId = child.id;
            state.output = child.id;
            after.async(() -> start(child.id));
        } catch (IllegalArgumentException e) {
            state.status = TaskStatus.FAILED;
            state.error = cap(e.getMessage(), 1900);
            state.finishedAt = now;
            log(state, e.getMessage() + "\n");
        }
    }

    private void finished(Execution run) {
        publish(run);
        if (run.parentTaskRunId != null) {
            String parentTask = run.parentTaskRunId;
            after.async(() -> subflowFinished(parentTask));
        }
        after.now(() -> signals.signal(DISPATCH));
    }

    private void log(TaskRun state, String chunk) {
        TaskLog entry = new TaskLog();
        entry.taskRunId = state.id;
        entry.attempt = state.attempt;
        entry.chunk = cap(chunk, 65536);
        logs.save(entry);
    }

    private void publish(Execution run) {
        EventBus.Event event = EventBus.Event.execution(run.workflowId, run.id, run.status.name());
        after.now(() -> events.publish(event));
    }

    private void publish(Execution run, TaskRun state) {
        EventBus.Event event = EventBus.Event.task(run.workflowId, run.id, state.id, state.taskId, state.status.name(), state.attempt);
        after.now(() -> events.publish(event));
    }

    private Map<String, TaskRun> runs(Execution run) {
        Map<String, TaskRun> runs = new LinkedHashMap<>();
        for (TaskRun state : tasks.findByExecutionIdOrderByPositionAsc(run.id)) runs.put(state.taskId, state);
        return runs;
    }

    public Flow flow(Execution run) { return definitions.compile(run.definition, run.definitionHash); }

    public Map<String, String> inputs(Execution run) {
        try { return json.readValue(run.parameters, new TypeReference<>() {}); } catch (Exception e) { return Map.of(); }
    }

    static String cap(String value, int max) { return value.length() > max ? value.substring(0, max) : value; }
}
