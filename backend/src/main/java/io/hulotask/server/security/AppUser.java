package io.hulotask.server.security;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.*;
@Entity @Table(name="app_user")
public class AppUser {
    @Id public String username;
    public String displayName;
    @Enumerated(EnumType.STRING)public Role role;
    public boolean enabled=true;
    public Instant createdAt=Instant.now();
    @JsonIgnore @Column(nullable=false)public String passwordHash;
    @ElementCollection(fetch=FetchType.EAGER)@CollectionTable(name="user_resource_grant",joinColumns=@JoinColumn(name="username"))@MapKeyColumn(name="workflow_id")
    public Map<String,ResourceGrant> grants=new HashMap<>();
    @Version @JsonIgnore public long version;
}
