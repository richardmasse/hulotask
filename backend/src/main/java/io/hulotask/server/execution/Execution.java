package io.hulotask.server.execution;

import io.hulotask.server.namespace.Namespaces;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
public class Execution {
    @Id public String id = UUID.randomUUID().toString();
    public String workflowId;
    /** Namespace of the workflow, copied so lists can be filtered and scoped in the database. */
    public String namespace = Namespaces.DEFAULT;
    @Enumerated(EnumType.STRING) public ExecutionStatus status = ExecutionStatus.QUEUED;
    public String triggerType;
    public String parentExecutionId;
    /** Task run of the parent execution waiting for this subflow. */
    public String parentTaskRunId;
    public int depth;
    public String scheduleId;
    public Instant scheduledFor;
    /** workflow|schedule|instant: unique, so a scheduled occurrence can never be queued twice. */
    public String occurrenceKey;
    /** Copy of the workflow's concurrency limit, read by the dispatcher without parsing YAML. */
    public Integer concurrencyLimit;
    public Instant createdAt = Instant.now();
    public Instant startedAt;
    public Instant finishedAt;
    @Column(length = 200000) public String definition;
    /** SHA-256 of {@link #definition}: key of the compiled-definition cache. */
    public String definitionHash;
    @Column(length = 200000) public String parameters;
    @Column(length = 2000) public String error;
    @Version public long version;
}
