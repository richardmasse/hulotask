package io.hulotask.server.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.hulotask.protocol.AgentProtocol.JobDescriptor;
import io.hulotask.protocol.AgentProtocol.RegisterRequest;
import io.hulotask.server.engine.AfterCommit;
import io.hulotask.server.engine.EventBus;
import io.hulotask.server.engine.Tx;
import io.hulotask.server.namespace.Namespaces;
import io.hulotask.server.workflow.Definitions;
import java.time.Instant;
import java.util.*;
import java.util.function.Predicate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Keeps track of connected agents and of the job catalog they publish. */
@Service
public class AgentRegistry {
    public static final int ONLINE_SECONDS = 45;
    private final AgentInstanceRepository agents;
    private final JobDefinitionRepository jobs;
    private final Tx tx;
    private final AfterCommit after;
    private final EventBus events;
    private final ObjectMapper json;
    private final Namespaces namespaces;

    public AgentRegistry(AgentInstanceRepository agents, JobDefinitionRepository jobs, Tx tx, AfterCommit after, EventBus events, ObjectMapper json, Namespaces namespaces) {
        this.agents = agents; this.jobs = jobs; this.tx = tx; this.after = after; this.events = events; this.json = json; this.namespaces = namespaces;
    }

    public void register(RegisterRequest request) {
        validate(request);
        request.jobs().stream().map(job -> Namespaces.normalize(job.namespace())).distinct().forEach(namespaces::require);
        tx.run(() -> {
            Instant now = Instant.now();
            for (JobDescriptor descriptor : request.jobs()) {
                JobDefinition job = jobs.findById(descriptor.name()).orElseGet(JobDefinition::new);
                if (job.workerGroup != null && !job.workerGroup.equals(request.workerGroup()))
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Job " + descriptor.name() + " is already published by worker group " + job.workerGroup);
                job.name = descriptor.name();
                job.namespace = Namespaces.normalize(descriptor.namespace());
                job.label = descriptor.label() == null || descriptor.label().isBlank() ? null : truncate(descriptor.label().trim(), 200);
                job.workerGroup = request.workerGroup();
                job.appName = request.appName();
                job.description = descriptor.description() == null ? null : truncate(descriptor.description(), 2000);
                try { job.paramsSchema = json.writeValueAsString(descriptor.paramsSchema() == null ? Map.of("type", "object", "properties", Map.of()) : descriptor.paramsSchema()); }
                catch (Exception e) { throw new IllegalArgumentException("Invalid parameter schema for " + descriptor.name()); }
                if (job.paramsSchema.length() > 100000) throw new IllegalArgumentException("Parameter schema too large for " + descriptor.name());
                job.timeoutSeconds = descriptor.timeoutSeconds();
                job.retries = descriptor.retries();
                job.retryDelaySeconds = descriptor.retryDelaySeconds();
                job.concurrency = descriptor.concurrency();
                job.updatedAt = now;
                jobs.save(job);
            }
            AgentInstance instance = agents.findById(request.instanceId()).orElseGet(AgentInstance::new);
            instance.id = request.instanceId();
            instance.workerGroup = request.workerGroup();
            instance.appName = truncate(Objects.toString(request.appName(), request.workerGroup()), 200);
            instance.appVersion = request.version() == null ? null : truncate(request.version(), 100);
            instance.host = request.host() == null ? null : truncate(request.host(), 200);
            instance.capacity = request.capacity();
            instance.registeredAt = now;
            instance.lastSeen = now;
            agents.save(instance);
            after.now(() -> events.publish(EventBus.Event.global("catalog", request.workerGroup())));
        });
    }

    public void touch(String instanceId) { agents.touch(instanceId, Instant.now()); }

    public void deregister(String instanceId) {
        agents.findById(instanceId).ifPresent(instance -> {
            agents.delete(instance);
            events.publish(EventBus.Event.global("catalog", instance.workerGroup));
        });
    }

    public boolean online(String group) {
        return agents.existsByWorkerGroupAndLastSeenAfter(group, Instant.now().minusSeconds(ONLINE_SECONDS));
    }

    /**
     * True while a connected instance of the application publishes the job. Registering refreshes all the jobs an
     * instance publishes, so a job older than the last registration of every online instance is a leftover:
     * renamed, moved to another namespace or removed from the code.
     */
    public boolean published(JobDefinition job) { return published(job, agents.findAll()); }

    private static boolean published(JobDefinition job, List<AgentInstance> instances) {
        Instant threshold = Instant.now().minusSeconds(ONLINE_SECONDS);
        return instances.stream().anyMatch(instance -> job.workerGroup.equals(instance.workerGroup)
                && instance.lastSeen != null && instance.lastSeen.isAfter(threshold)
                && (instance.registeredAt == null || job.updatedAt != null && !job.updatedAt.isBefore(instance.registeredAt)));
    }

    /** Groups → instances → visible jobs, for the console. */
    public List<Map<String, Object>> overview(Predicate<JobDefinition> visible) {
        Instant threshold = Instant.now().minusSeconds(ONLINE_SECONDS);
        Map<String, Map<String, Object>> groups = new TreeMap<>();
        List<AgentInstance> known = agents.findAll();
        for (AgentInstance instance : known) {
            var group = group(groups, instance.workerGroup);
            @SuppressWarnings("unchecked") var instances = (List<Map<String, Object>>) group.get("instances");
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", instance.id);
            view.put("appName", instance.appName);
            view.put("version", instance.appVersion);
            view.put("host", instance.host);
            view.put("capacity", instance.capacity);
            view.put("registeredAt", instance.registeredAt);
            view.put("lastSeen", instance.lastSeen);
            view.put("online", instance.lastSeen != null && instance.lastSeen.isAfter(threshold));
            instances.add(view);
            if (Boolean.TRUE.equals(view.get("online"))) group.put("online", true);
        }
        for (JobDefinition job : jobs.findAll()) {
            if (!visible.test(job)) continue;
            @SuppressWarnings("unchecked") var list = (List<Map<String, Object>>) group(groups, job.workerGroup).get("jobs");
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("name", job.name);
            view.put("namespace", job.namespace);
            view.put("label", job.label);
            view.put("description", job.description);
            view.put("timeoutSeconds", job.timeoutSeconds);
            view.put("retries", job.retries);
            view.put("concurrency", job.concurrency);
            view.put("updatedAt", job.updatedAt);
            view.put("published", published(job, known));
            list.add(view);
        }
        return new ArrayList<>(groups.values());
    }

    private Map<String, Object> group(Map<String, Map<String, Object>> groups, String name) {
        return groups.computeIfAbsent(name, key -> {
            Map<String, Object> group = new LinkedHashMap<>();
            group.put("name", key);
            group.put("online", false);
            group.put("instances", new ArrayList<Map<String, Object>>());
            group.put("jobs", new ArrayList<Map<String, Object>>());
            return group;
        });
    }

    private void validate(RegisterRequest request) {
        if (request == null || request.instanceId() == null || !request.instanceId().matches("[a-zA-Z0-9_.:-]{1,120}"))
            throw new IllegalArgumentException("instanceId is required (1–120 letters, digits, . _ : -)");
        if (request.workerGroup() == null || !request.workerGroup().matches(Definitions.ID) || request.workerGroup().startsWith("__"))
            throw new IllegalArgumentException("workerGroup must contain 1–80 letters, digits, underscores or hyphens");
        if (request.workerGroup().equals("default") && !request.instanceId().startsWith("builtin-"))
            throw new IllegalArgumentException("The default worker group is reserved for the built-in agent");
        if (request.capacity() < 1 || request.capacity() > 1024) throw new IllegalArgumentException("capacity must be between 1 and 1024");
        if (request.jobs() == null || request.jobs().size() > 500) throw new IllegalArgumentException("Publish up to 500 jobs");
        Set<String> names = new HashSet<>();
        for (JobDescriptor job : request.jobs()) {
            if (job == null || job.name() == null || !job.name().matches("[a-zA-Z0-9_.-]{1,161}") || !names.add(job.name()))
                throw new IllegalArgumentException("Job names must be unique and contain 1–120 letters, digits, dots, underscores or hyphens");
            String namespace = Namespaces.normalize(job.namespace());
            if (!Namespaces.DEFAULT.equals(namespace) && !job.name().startsWith(namespace + "."))
                throw new IllegalArgumentException("Job " + job.name() + ": the key of a job of namespace " + namespace + " must start with " + namespace + ".");
            if (job.timeoutSeconds() != null && (job.timeoutSeconds() < 1 || job.timeoutSeconds() > 86400))
                throw new IllegalArgumentException("Job " + job.name() + ": timeoutSeconds must be between 1 and 86400");
            if (job.retries() != null && (job.retries() < 0 || job.retries() > 10))
                throw new IllegalArgumentException("Job " + job.name() + ": retries must be between 0 and 10");
            if (job.retryDelaySeconds() != null && (job.retryDelaySeconds() < 0 || job.retryDelaySeconds() > 3600))
                throw new IllegalArgumentException("Job " + job.name() + ": retryDelaySeconds must be between 0 and 3600");
        }
    }

    private static String truncate(String value, int max) { return value.length() > max ? value.substring(0, max) : value; }
}
