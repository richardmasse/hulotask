package io.hulotask.server.security;
import jakarta.persistence.*;
import java.time.Instant;
@Entity public class UserSession {
    @Id public String tokenHash;
    public String username;
    public Instant expiresAt;
}
