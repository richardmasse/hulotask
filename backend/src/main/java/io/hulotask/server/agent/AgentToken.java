package io.hulotask.server.agent;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import java.time.Instant;

/** A bearer token accepted from agents. Only its SHA-256 hash is stored; {@code prefix} helps recognise it. */
@Entity @Table(name = "agent_token")
public class AgentToken {
    @Id public String id;
    @Column(nullable = false, length = 120) public String name;
    @JsonIgnore @Column(nullable = false, unique = true, length = 64) public String tokenHash;
    public String prefix;
    public boolean enabled = true;
    public Instant createdAt = Instant.now();
    public String createdBy;
    public Instant lastUsedAt;
}
