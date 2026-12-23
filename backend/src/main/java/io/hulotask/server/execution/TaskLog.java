package io.hulotask.server.execution;

import jakarta.persistence.*;
import java.time.Instant;

/** Append-only log chunk. Writing logs never rewrites the task run row. */
@Entity
public class TaskLog {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
    public String taskRunId;
    public int attempt;
    @Column(length = 65536) public String chunk;
    public Instant createdAt = Instant.now();
}
