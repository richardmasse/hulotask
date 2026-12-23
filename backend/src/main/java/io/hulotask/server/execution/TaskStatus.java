package io.hulotask.server.execution;

/**
 * Life cycle of a task run: PENDING (waiting for dependencies) → READY (queued for a worker) →
 * RUNNING (leased by a worker) → SUCCESS | FAILED | SKIPPED | CANCELLED.
 * A failed attempt with retries left goes back to READY.
 */
public enum TaskStatus {
    PENDING, READY, RUNNING, SUCCESS, FAILED, SKIPPED, CANCELLED, INTERRUPTED;

    public boolean terminal() { return this != PENDING && this != READY && this != RUNNING; }
}
