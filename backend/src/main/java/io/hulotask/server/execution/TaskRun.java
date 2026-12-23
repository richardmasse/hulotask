package io.hulotask.server.execution;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
public class TaskRun {
    @Id public String id = UUID.randomUUID().toString();
    public String executionId;
    public String taskId;
    /** Position of the task in the workflow definition, for stable ordering. */
    public int position;
    public String type;
    public String job;
    public String workerGroup;
    @Enumerated(EnumType.STRING) public TaskStatus status = TaskStatus.PENDING;
    public int attempt;
    /** Index of the current forEach item. */
    public int iteration;
    public int timeoutSeconds;
    public Integer exitCode;
    public Instant readyAt;
    public Instant startedAt;
    public Instant claimedAt;
    public Instant finishedAt;
    public Instant leaseUntil;
    public String workerId;
    public boolean cancelRequested;
    public String childExecutionId;
    @Column(length = 100000) public String output = "";
    @Column(length = 2000) public String error;
    @JsonIgnore @Version public long version;
}
