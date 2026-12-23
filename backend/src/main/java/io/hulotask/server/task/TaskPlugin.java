package io.hulotask.server.task;

import io.hulotask.protocol.AgentProtocol.Assignment;
import io.hulotask.server.workflow.Flow;
import java.util.Map;
import java.util.function.Consumer;

/**
 * A task type executed by the orchestrator's built-in agent: a Spring component of the server, or an
 * installed plugin (see {@link io.hulotask.server.plugins.PluginManager}).
 * The schema drives the designer's property form; {@link #validate} runs when a workflow is saved.
 */
public interface TaskPlugin {
    String type();

    Result execute(Flow.Task task, Map<String, String> inputs, Consumer<String> log) throws Exception;

    /** Entry point of the built-in agent; the assignment adds the run's identity and interpolated {@code params}. */
    default Result execute(Assignment assignment, Flow.Task task, Consumer<String> log) throws Exception {
        return execute(task, assignment.inputs(), log);
    }
    /** Installed plugins take their fields from {@code params}; built-in types use top-level YAML fields. */
    default boolean installed() { return false; }

    default String label() { return type(); }
    default String description() { return ""; }
    /** JSON Schema of the task's type-specific fields (top-level YAML fields). */
    default Map<String, Object> schema() { return Map.of("type", "object", "properties", Map.of()); }
    /** Throws {@link IllegalArgumentException} when the task is invalid. */
    default void validate(Flow.Task task) {}

    record Result(int exitCode, String output) {}
}
