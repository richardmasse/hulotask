package io.hulotask.server.workflow;

/** A validation error, attached to a task when it concerns one, so the designer can highlight the node. */
public class DefinitionException extends IllegalArgumentException {
    private final String taskId;

    public DefinitionException(String taskId, String message) {
        super(message);
        this.taskId = taskId;
    }

    public String taskId() { return taskId; }
}
