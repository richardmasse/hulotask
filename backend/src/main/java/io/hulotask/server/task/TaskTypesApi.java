package io.hulotask.server.task;

import io.hulotask.server.agent.AgentInstanceRepository;
import io.hulotask.server.agent.AgentRegistry;
import io.hulotask.server.agent.JobDefinition;
import io.hulotask.server.agent.JobDefinitionRepository;
import io.hulotask.server.engine.EventBus;
import io.hulotask.server.security.Access;
import io.hulotask.server.security.AppUser;
import io.hulotask.server.security.Role;
import io.hulotask.server.workflow.Definitions;
import io.hulotask.server.workflow.WorkflowRepository;
import java.time.Instant;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/**
 * Describes every task type with a JSON Schema, for the designer's palette and generated forms:
 * built-in plugins, subflows, and jobs published by connected applications.
 */
@RestController
@RequestMapping("/api")
public class TaskTypesApi {
    private final Definitions definitions;
    private final JobDefinitionRepository jobs;
    private final AgentInstanceRepository agents;
    private final AgentRegistry registry;
    private final Access access;
    private final WorkflowRepository workflows;
    private final EventBus events;

    public TaskTypesApi(Definitions definitions, JobDefinitionRepository jobs, AgentInstanceRepository agents, AgentRegistry registry, Access access,
                        WorkflowRepository workflows, EventBus events) {
        this.definitions = definitions; this.jobs = jobs; this.agents = agents; this.registry = registry; this.access = access;
        this.workflows = workflows; this.events = events;
    }

    @GetMapping("/task-types")
    public Map<String, Object> taskTypes() {
        AppUser user = access.user();
        Instant threshold = Instant.now().minusSeconds(AgentRegistry.ONLINE_SECONDS);
        Set<String> online = new HashSet<>();
        agents.findAll().forEach(a -> { if (a.lastSeen != null && a.lastSeen.isAfter(threshold)) online.add(a.workerGroup); });

        List<Map<String, Object>> types = new ArrayList<>();
        for (TaskPlugin plugin : definitions.plugins().values())
            types.add(type(plugin.type(), null, plugin.label(), plugin.installed() ? "plugin" : "builtin", plugin.description(), "default", online.contains("default"), plugin.schema(), Map.of()));
        types.add(type("subflow", null, "Subflow", "flow", "Runs another workflow and waits for its result.", null, true,
                Map.of("type", "object", "required", List.of("workflow"), "properties", Map.of(
                        "workflow", Map.of("type", "string", "title", "Workflow", "x-widget", "workflow"))), Map.of()));
        for (JobDefinition job : jobs.findAll(org.springframework.data.domain.Sort.by("workerGroup", "name"))) {
            if (!Access.canSeeJob(user, job)) continue;
            Map<String, Object> defaults = new LinkedHashMap<>();
            if (job.timeoutSeconds != null) defaults.put("timeoutSeconds", job.timeoutSeconds);
            if (job.retries != null) defaults.put("retries", job.retries);
            if (job.retryDelaySeconds != null) defaults.put("retryDelaySeconds", job.retryDelaySeconds);
            if (job.concurrency != null) defaults.put("concurrency", job.concurrency);
            Map<String, Object> entry = type("job", job.name, job.label == null ? job.name : job.label, "job", job.description, job.workerGroup, online.contains(job.workerGroup),
                    definitions.readJson(job.paramsSchema), defaults);
            entry.put("appName", job.appName);
            entry.put("namespace", job.namespace);
            types.add(entry);
        }
        return Map.of("common", common(), "types", types);
    }

    @GetMapping("/agents")
    public List<Map<String, Object>> agents() {
        AppUser user = access.user();
        return registry.overview(job -> Access.canSeeJob(user, job));
    }

    /** Forgets a job its application no longer publishes. A job still published would come back by itself. */
    @DeleteMapping("/jobs/{name}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteJob(@PathVariable String name) {
        AppUser user = access.user();
        JobDefinition job = jobs.findById(name).filter(found -> Access.canSeeJob(user, found))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Job inconnu"));
        access.requireNamespaceAdmin(job.namespace);
        if (registry.published(job))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "L'application connectée publie encore ce job : retirez-le de son code ou arrêtez-la d'abord");
        List<String> users = workflows.findAll().stream().filter(flow -> definitions.jobKeys(flow.yaml).contains(job.name)).map(flow -> flow.id).sorted().toList();
        if (!users.isEmpty()) {
            String visible = String.join(", ", users.stream().filter(id -> access.allows(id, false, Role.READER)).toList());
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Ce job est utilisé par " + users.size() + " workflow(s)"
                    + (visible.isEmpty() ? "" : " : " + visible) + ". Choisissez-y d'abord un autre job");
        }
        jobs.delete(job);
        events.publish(EventBus.Event.global("catalog", job.workerGroup));
    }

    private Map<String, Object> type(String type, String job, String label, String category, String description, String group, boolean online,
                                     Map<String, Object> schema, Map<String, Object> defaults) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("type", type);
        if (job != null) entry.put("job", job);
        entry.put("label", label);
        entry.put("category", category);
        entry.put("description", description);
        entry.put("group", group);
        entry.put("online", online);
        entry.put("schema", schema);
        entry.put("defaults", defaults);
        return entry;
    }

    /** Fields shared by every task type. */
    static Map<String, Object> common() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("description", Map.of("type", "string", "title", "Description", "maxLength", 500));
        properties.put("timeoutSeconds", Map.of("type", "integer", "title", "Timeout (s)", "minimum", 1, "maximum", 86400, "default", 300));
        properties.put("retries", Map.of("type", "integer", "title", "Nouvelles tentatives", "minimum", 0, "maximum", 10, "default", 0));
        properties.put("retryDelaySeconds", Map.of("type", "integer", "title", "Délai entre tentatives (s)", "minimum", 0, "maximum", 3600, "default", 1));
        properties.put("continueOnFailure", Map.of("type", "boolean", "title", "Tolérer l'échec",
                "description", "Les tâches suivantes s'exécutent et le workflow n'échoue pas."));
        properties.put("condition", Map.of("type", "string", "title", "Condition", "x-widget", "expression",
                "description", "condition.help"));
        properties.put("forEach", Map.of("type", "array", "title", "Boucle (forEach)", "items", Map.of("type", "string"),
                "description", "Une exécution par élément, exposé en ${item} / HULOTASK_INPUT_ITEM"));
        return Map.of("type", "object", "properties", properties);
    }
}
