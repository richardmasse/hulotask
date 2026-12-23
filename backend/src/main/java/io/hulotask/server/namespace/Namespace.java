package io.hulotask.server.namespace;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * A namespace partitions workflows and executions: the same id may exist in
 * several namespaces, references resolve inside the namespace of the definition that holds them, and
 * grants can cover a whole namespace ({@code finance.*}).
 */
@Entity
public class Namespace {
    @Id public String id;
    @Column(length = 500) public String description;
    public Instant createdAt = Instant.now();
    @Version public long version;
}
