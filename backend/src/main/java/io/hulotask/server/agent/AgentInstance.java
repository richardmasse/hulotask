package io.hulotask.server.agent;

import jakarta.persistence.*;
import java.time.Instant;

/** A running agent process: the built-in agent or one instance of a connected application. */
@Entity
public class AgentInstance {
    @Id public String id;
    public String workerGroup;
    public String appName;
    public String appVersion;
    public String host;
    public int capacity;
    public Instant registeredAt;
    public Instant lastSeen;
}
