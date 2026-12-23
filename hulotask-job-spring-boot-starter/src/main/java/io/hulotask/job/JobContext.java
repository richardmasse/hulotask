package io.hulotask.job;

import java.util.Map;

/** Runtime context of one job attempt. Inject it as a parameter of a {@link HulotaskJob} method. */
public interface JobContext {
    String executionId();
    String workflowId();
    String taskId();
    String taskRunId();
    int attempt();
    /** Current forEach item, or null. */
    String item();
    /** Workflow inputs of the execution. */
    Map<String, String> inputs();

    /** Appends a line to the task log, streamed live to the console. SLF4J-style {@code {}} placeholders. */
    void log(String message, Object... args);

    /** Reports progress (0–100); shown as a progress bar in the console. */
    void progress(int percent);

    /** True once the execution was cancelled or the attempt timed out. Long jobs should check it regularly. */
    boolean isCancelled();

    /** Throws {@link JobCancelledException} when {@link #isCancelled()}. */
    default void checkCancelled() { if (isCancelled()) throw new JobCancelledException(); }
}
