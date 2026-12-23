package io.hulotask.server.execution;

/** Life cycle of a workflow execution: QUEUED → RUNNING → SUCCESS | FAILED | CANCELLED. */
public enum ExecutionStatus {
    QUEUED, RUNNING, SUCCESS, FAILED, CANCELLED,
    /** Legacy: executions interrupted by a restart of the pre-0.2 engine. */
    INTERRUPTED;

    public boolean active() { return this == QUEUED || this == RUNNING; }
}
