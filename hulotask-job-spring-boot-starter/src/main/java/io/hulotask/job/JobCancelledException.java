package io.hulotask.job;

/** Thrown by {@link JobContext#checkCancelled()} to stop a cancelled job. */
public class JobCancelledException extends RuntimeException {
    public JobCancelledException() { super("Job cancelled"); }
}
