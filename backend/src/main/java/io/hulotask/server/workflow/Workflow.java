package io.hulotask.server.workflow;

import io.hulotask.server.namespace.Namespaces;
import jakarta.persistence.*;
import java.time.Instant;

@Entity
public class Workflow {
    /** Storage key: the id, prefixed with {@code namespace.} outside the default namespace. */
    @Id public String id;
    public String namespace = Namespaces.DEFAULT;
    @Column(length = 200000, nullable = false) public String yaml;
    /** Display name; the id stands in when it is missing. */
    @Column(length = 120) public String name;
    @Column(length = 500) public String description;
    public Instant updatedAt;
    public boolean enabled = true;
    public Instant nextFire;
    /** Designer layout (node positions), JSON. Not part of the executable definition. */
    @Column(length = 100000) public String layout;
    @Version public long version;
}
