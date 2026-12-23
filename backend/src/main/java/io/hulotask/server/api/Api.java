package io.hulotask.server.api;

import io.hulotask.server.engine.Engine;
import io.hulotask.server.engine.EventBus;
import io.hulotask.server.execution.Execution;
import io.hulotask.server.execution.ExecutionStatus;
import io.hulotask.server.schedule.Schedules;
import io.hulotask.server.security.Access;
import io.hulotask.server.security.AppUser;
import io.hulotask.server.security.Role;
import io.hulotask.server.workflow.Flow;
import io.hulotask.server.workflow.Workflow;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api")
public class Api {
    private final Engine engine;
    private final Access access;
    private final Schedules schedules;
    private final EventBus events;

    public Api(Engine engine, Access access, Schedules schedules, EventBus events) {
        this.engine = engine; this.access = access; this.schedules = schedules; this.events = events;
    }

    public record DefinitionRequest(String yaml, String layout) {
        public DefinitionRequest(String yaml) { this(yaml, null); }
    }
    public record BackfillRequest(Instant from, Instant to) {}

    // ------------------------------------------------------------------ workflows

    private Workflow saveWorkflow(DefinitionRequest request) {
        Flow flow = engine.definitions.parse(request.yaml());
        for (String id : Optional.ofNullable(flow.scheduleIds()).orElse(List.of()))
            if (!schedules.definitions.existsById(id)) throw new IllegalArgumentException("Planification inconnue : " + id);
        Workflow saved = engine.save(request.yaml(), request.layout());
        schedules.transactions.executeWithoutResult(status -> schedules.sync(saved));
        events.publish(EventBus.Event.global("workflow", saved.id));
        return saved;
    }

    /** Workflows the user may read; {@code namespace} narrows the list to one namespace. */
    @GetMapping("/workflows")
    public List<Workflow> workflows(@RequestParam(required = false) String namespace) {
        return engine.workflows.findAll(Sort.by("namespace", "id")).stream()
                .filter(w -> namespace == null || namespace.equals(w.namespace))
                .filter(w -> access.allows(w.id, false, Role.READER)).toList();
    }

    @GetMapping("/workflows/{id}")
    public Workflow workflow(@PathVariable String id) {
        access.require(id, false, Role.READER);
        return engine.workflow(id);
    }

    /** Writers edit existing workflows; creating one takes an administrator of its namespace. */
    private void requireSave(String key) { access.require(key, false, engine.workflows.existsById(key) ? Role.WRITER : Role.ADMIN); }

    @PostMapping("/workflows")
    public Workflow save(@RequestBody DefinitionRequest request) {
        Flow flow = engine.definitions.parse(request.yaml());
        requireSave(flow.key());
        checkReferences(request.yaml(), flow);
        return saveWorkflow(request);
    }

    @PutMapping("/workflows/{id}")
    public Workflow update(@PathVariable String id, @RequestBody DefinitionRequest request) {
        requireSave(id);
        Flow flow = engine.definitions.parse(request.yaml());
        if (!flow.key().equals(id)) throw new IllegalArgumentException("Workflow id and namespace must match the URL");
        checkReferences(request.yaml(), flow);
        return saveWorkflow(request);
    }

    /** Saves only the designer layout; does not change the executable definition. */
    @PutMapping("/workflows/{id}/layout")
    public Workflow layout(@PathVariable String id, @RequestBody Map<String, String> request) {
        access.require(id, false, Role.WRITER);
        String layout = request.get("layout");
        if (layout == null || layout.length() > 100000) throw new IllegalArgumentException("layout is required (100 KB maximum)");
        return schedules.transactions.execute(status -> {
            Workflow workflow = engine.workflow(id);
            workflow.layout = layout;
            return engine.workflows.save(workflow);
        });
    }

    @PatchMapping("/workflows/{id}")
    public Workflow enabled(@PathVariable String id, @RequestBody Map<String, Boolean> request) {
        access.require(id, false, Role.ADMIN);
        if (request.get("enabled") == null) throw new IllegalArgumentException("enabled is required");
        Workflow saved = schedules.transactions.execute(status -> {
            Workflow flow = engine.workflow(id);
            flow.enabled = request.get("enabled");
            return engine.workflows.save(flow);
        });
        events.publish(EventBus.Event.global("workflow", id));
        return saved;
    }

    @DeleteMapping("/workflows/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String id) {
        access.require(id, false, Role.ADMIN);
        engine.workflow(id);
        if (engine.executions.existsByWorkflowIdAndStatusIn(id, List.of(ExecutionStatus.RUNNING, ExecutionStatus.QUEUED)))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cancel active executions before deleting");
        schedules.transactions.executeWithoutResult(status -> {
            engine.workflows.deleteById(id);
            schedules.bindings.deleteAll(schedules.bindings.findByWorkflowId(id));
        });
        events.publish(EventBus.Event.global("workflow", id));
    }

    /** Validates without saving. Errors carry the offending {@code taskId} when there is one. */
    @PostMapping("/workflows/validate")
    public Flow validate(@RequestBody DefinitionRequest request) {
        Flow flow = engine.definitions.parse(request.yaml());
        access.require(flow.key(), false, Role.READER);
        return flow;
    }

    // ------------------------------------------------------------------ executions

    @PostMapping("/workflows/{id}/executions")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Execution start(@PathVariable String id, @RequestBody(required = false) Map<String, String> inputs) {
        access.require(id, true, Role.RUN);
        checkSubflows(engine.definitions.parse(engine.workflow(id).yaml), new HashSet<>());
        return engine.start(id, inputs, "API");
    }

    @PostMapping("/triggers/{id}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Execution trigger(@PathVariable String id, @RequestBody(required = false) Map<String, String> inputs) {
        access.require(id, true, Role.RUN);
        checkSubflows(engine.definitions.parse(engine.workflow(id).yaml), new HashSet<>());
        return engine.start(id, inputs, "EVENT");
    }

    @PostMapping("/workflows/{id}/backfill")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public List<Execution> backfill(@PathVariable String id, @RequestBody BackfillRequest request) {
        access.require(id, true, Role.RUN);
        checkSubflows(engine.definitions.parse(engine.workflow(id).yaml), new HashSet<>());
        if (request.from() == null || request.to() == null) throw new IllegalArgumentException("from and to are required ISO timestamps");
        return engine.backfill(id, request.from(), request.to());
    }

    public record TimelineRun(String id, String workflowId, String namespace, ExecutionStatus status, String triggerType, Instant createdAt, Instant startedAt,
                              Instant finishedAt, String error, String scheduleId, String parentExecutionId) {
        static TimelineRun of(Execution run) {
            return new TimelineRun(run.id, run.workflowId, run.namespace, run.status, run.triggerType, run.createdAt, run.startedAt, run.finishedAt,
                    run.error, run.scheduleId, run.parentExecutionId);
        }
    }
    public record TimelinePage(List<TimelineRun> items, boolean hasNext) {}

    /** The executions the current user may read, as a database predicate (no in-memory filtering). */
    private Specification<Execution> visible(String namespace) {
        Specification<Execution> scope = namespace == null ? (root, query, cb) -> cb.conjunction()
                : (root, query, cb) -> cb.equal(root.get("namespace"), namespace);
        AppUser user = access.user();
        if (access.platformAdmin()) return scope;
        // Most specific grant wins: workflow key, then namespace.*, then *.
        Set<String> workflowScopes = new HashSet<>(), namespaceScopes = new HashSet<>();
        List<String> allowedWorkflows = new ArrayList<>(), allowedNamespaces = new ArrayList<>();
        user.grants.forEach((key, grant) -> {
            if (key.equals("*")) return;
            boolean readable = grant.executionRole.permits(Role.READER);
            if (key.endsWith(".*")) {
                String ns = key.substring(0, key.length() - 2);
                namespaceScopes.add(ns);
                if (readable) allowedNamespaces.add(ns);
            } else {
                workflowScopes.add(key);
                if (readable) allowedWorkflows.add(key);
            }
        });
        boolean wildcard = access.allows("*", true, Role.READER);
        Specification<Execution> grants = (root, query, cb) -> {
            List<jakarta.persistence.criteria.Predicate> any = new ArrayList<>();
            if (!allowedWorkflows.isEmpty()) any.add(root.get("workflowId").in(allowedWorkflows));
            var notWorkflowScoped = workflowScopes.isEmpty() ? cb.conjunction() : cb.not(root.get("workflowId").in(workflowScopes));
            if (!allowedNamespaces.isEmpty()) any.add(cb.and(notWorkflowScoped, root.get("namespace").in(allowedNamespaces)));
            if (wildcard) any.add(cb.and(notWorkflowScoped, namespaceScopes.isEmpty() ? cb.conjunction() : cb.not(root.get("namespace").in(namespaceScopes))));
            return any.isEmpty() ? cb.disjunction() : cb.or(any.toArray(jakarta.persistence.criteria.Predicate[]::new));
        };
        return scope.and(grants);
    }

    @GetMapping("/executions/timeline")
    public TimelinePage timeline(@RequestParam Instant from, @RequestParam Instant to, @RequestParam(defaultValue = "0") int page,
                                 @RequestParam(defaultValue = "500") int size, @RequestParam(required = false) String namespace) {
        if (!from.isBefore(to) || Duration.between(from, to).toDays() > 32 || page < 0 || size < 1 || size > 1000)
            throw new IllegalArgumentException("Période maximale : 32 jours, taille de page : 1-1000");
        Specification<Execution> dates = (root, query, cb) -> cb.and(cb.greaterThanOrEqualTo(root.get("createdAt"), from), cb.lessThanOrEqualTo(root.get("createdAt"), to));
        var result = engine.executions.findAll(dates.and(visible(namespace)), PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt", "id")));
        return new TimelinePage(result.getContent().stream().map(TimelineRun::of).toList(), result.hasNext());
    }

    /** Latest 100 visible executions, without their definition snapshots. */
    @GetMapping("/executions")
    public List<TimelineRun> executions(@RequestParam(required = false) String namespace) {
        return engine.executions.findAll(visible(namespace), PageRequest.of(0, 100, Sort.by(Sort.Direction.DESC, "createdAt", "id")))
                .getContent().stream().map(TimelineRun::of).toList();
    }

    @GetMapping("/executions/{id}")
    public Execution execution(@PathVariable String id) {
        Execution run = engine.get(id);
        access.require(run.workflowId, true, Role.READER);
        return run;
    }

    @GetMapping("/executions/{id}/tasks")
    public List<Engine.TaskView> tasks(@PathVariable String id) {
        execution(id);
        return engine.taskViews(id);
    }

    @PostMapping("/executions/{id}/cancel")
    public Execution cancel(@PathVariable String id) {
        access.require(engine.get(id).workflowId, true, Role.RUN);
        return engine.cancel(id);
    }

    @PostMapping("/executions/{id}/replay")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Execution replay(@PathVariable String id) {
        Execution run = engine.get(id);
        access.require(run.workflowId, true, Role.RUN);
        checkSubflows(engine.definitions.compile(run.definition, run.definitionHash), new HashSet<>());
        return engine.replay(id);
    }

    // ------------------------------------------------------------------ live events

    /**
     * Server-Sent Events: execution, task, workflow and catalog changes the user may see; plus the
     * log chunks of {@code execution} when given. Replaces polling in the console.
     */
    @GetMapping(path = "/stream", produces = "text/event-stream")
    public SseEmitter stream(@RequestParam(required = false) String execution) {
        AppUser user = access.user();
        if (execution != null) execution(execution);
        return events.subscribe(user, execution);
    }

    // ------------------------------------------------------------------ helpers

    /** Subflows need execution rights; jobs of another namespace need read access to it. */
    private void checkReferences(String source, Flow flow) {
        checkSubflows(flow, new HashSet<>());
        for (String namespace : engine.definitions.foreignNamespaces(source)) access.requireNamespaceReader(namespace);
    }

    private void checkSubflows(Flow flow, Set<String> visited) {
        if (!visited.add(flow.key())) return;
        if (visited.size() > 100) throw new IllegalArgumentException("Too many nested workflows");
        for (Flow.Task task : flow.tasks()) {
            if (!"subflow".equals(task.type())) continue;
            access.require(task.workflow(), true, Role.RUN);
            checkSubflows(engine.definitions.parse(engine.workflow(task.workflow()).yaml), visited);
        }
    }

    @GetMapping("/plugins")
    public List<Map<String, String>> plugins() {
        List<Map<String, String>> result = new ArrayList<>();
        engine.definitions.plugins().values().forEach(p -> result.add(Map.of("type", p.type(), "description", p.description())));
        result.add(Map.of("type", "subflow", "description", "Run a reusable workflow and wait for its result."));
        result.add(Map.of("type", "job", "description", "Run a job published by a connected application (@HulotaskJob)."));
        return result;
    }
}
