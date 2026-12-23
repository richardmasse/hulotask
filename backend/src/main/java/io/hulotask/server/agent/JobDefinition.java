package io.hulotask.server.agent;

import io.hulotask.server.namespace.Namespaces;
import jakarta.persistence.*;
import java.time.Instant;

/** A job published by a connected application through the agent protocol (annotation {@code @HulotaskJob}). */
@Entity
public class JobDefinition {
    /** Key: the job id in the default namespace, {@code namespace.id} elsewhere. */
    @Id public String name;
    public String namespace = Namespaces.DEFAULT;
    /** Display name; the key is shown when absent. */
    @Column(length = 200) public String label;
    public String workerGroup;
    public String appName;
    @Column(length = 2000) public String description;
    @Column(length = 100000) public String paramsSchema;
    public Integer timeoutSeconds;
    public Integer retries;
    public Integer retryDelaySeconds;
    public Integer concurrency;
    public Instant updatedAt;
}
