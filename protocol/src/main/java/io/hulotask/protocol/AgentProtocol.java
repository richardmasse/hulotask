package io.hulotask.protocol;

import java.util.List;
import java.util.Map;

/**
 * Messages exchanged between the orchestrator and its agents over HTTP/JSON.
 *
 * <p>Agents always initiate the connection (register, long-poll, heartbeat, logs, complete), so
 * applications never expose an inbound port. Every task attempt is identified by
 * {@code taskRunId + attempt + iteration}; the orchestrator ignores stale or duplicate reports,
 * which makes every call safe to retry.</p>
 */
public final class AgentProtocol {
    private AgentProtocol() {}

    /** Incremented on breaking changes. Sent as the {@code X-Hulotask-Protocol} header. */
    public static final String VERSION = "1";
    public static final String BASE_PATH = "/api/agent/v1";
    public static final String VERSION_HEADER = "X-Hulotask-Protocol";

    /**
     * A job published by an application, with its parameter JSON Schema. {@code name} is its key: the id in
     * the default namespace, {@code namespace.id} elsewhere. {@code namespace} and {@code label} (display
     * name) are absent from older SDKs.
     */
    public record JobDescriptor(String name, String description, Map<String, Object> paramsSchema,
                                Integer timeoutSeconds, Integer retries, Integer retryDelaySeconds,
                                Integer concurrency, String namespace, String label) {}

    public record RegisterRequest(String instanceId, String workerGroup, String appName, String version,
                                  String host, int capacity, List<JobDescriptor> jobs) {}

    public record RegisterResponse(int heartbeatSeconds, int leaseSeconds, int maxPollSeconds) {}

    public record PollRequest(String instanceId, String workerGroup, int max, int waitSeconds) {}

    /** One attempt of one task (one iteration for {@code forEach} tasks). */
    public record Assignment(String taskRunId, String executionId, String workflowId, String taskId,
                             String type, String job, int attempt, int iteration, String item,
                             int timeoutSeconds, Map<String, Object> params, Map<String, String> inputs) {}

    public record HeartbeatRequest(String instanceId, List<String> running) {}

    /** Task runs the agent must stop: cancelled by a user, timed out, or reassigned. */
    public record HeartbeatResponse(List<String> cancel) {}

    public record LogRequest(String instanceId, int attempt, int iteration, String chunk) {}

    public enum Outcome { SUCCESS, FAILED, CANCELLED }

    public record CompleteRequest(String instanceId, int attempt, int iteration, Outcome outcome,
                                  Integer exitCode, String output, String error) {}

    public record DeregisterRequest(String instanceId) {}
}
