package io.hulotask.plugin;

import java.util.Map;

/** One attempt of a task. */
public interface PluginContext {
    /** Parameters of the task, expressions replaced. */
    Map<String, Object> params();
    /** Inputs of the execution. */
    Map<String, String> inputs();
    String namespace();
    /** Key of the workflow: its id, prefixed with {@code namespace.} outside the default namespace. */
    String workflowId();
    String executionId();
    String taskId();
    /** 1 for the first attempt. */
    int attempt();
    int timeoutSeconds();

    /** Adds a line to the task's log, streamed to the console. */
    void log(String line);
    /** Updates the progress bar (0–100). */
    default void progress(int percent) { log("[progress] " + Math.max(0, Math.min(100, percent)) + "%"); }

    /** Text form of a parameter, or {@code fallback} when it is absent or blank. */
    default String param(String name, String fallback) {
        Object value = params().get(name);
        return value == null || value.toString().isBlank() ? fallback : value.toString().trim();
    }
}
