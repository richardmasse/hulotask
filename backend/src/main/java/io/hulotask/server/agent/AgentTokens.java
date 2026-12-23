package io.hulotask.server.agent;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Agent tokens, managed by super administrators from the console. A token is a random secret shown
 * once at creation; the database keeps its SHA-256 hash (the secret has 256 bits of entropy, so a fast
 * hash is enough and keeps the check cheap on every poll).
 */
@Service
public class AgentTokens {
    public static final String PREFIX = "hulotask_at_";
    private static final Duration TOUCH_INTERVAL = Duration.ofMinutes(1);
    private final AgentTokenRepository repository;
    private final SecureRandom random = new SecureRandom();

    public AgentTokens(AgentTokenRepository repository) { this.repository = repository; }

    public record Created(AgentToken token, String secret) {}
    public record TokenRequest(String name, Boolean enabled) {}

    public List<AgentToken> list() { return repository.findAllByOrderByCreatedAtAsc(); }

    public Created create(String name, String createdBy) {
        AgentToken token = new AgentToken();
        token.id = UUID.randomUUID().toString();
        token.name = name(name);
        token.createdBy = createdBy;
        return withNewSecret(token);
    }

    /** Replaces the token's secret: the former one is refused at once, the name and settings are kept. */
    public Created renew(String id) {
        AgentToken token = repository.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Agent token not found"));
        token.lastUsedAt = null;
        return withNewSecret(token);
    }

    private Created withNewSecret(AgentToken token) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String secret = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        token.tokenHash = hash(secret);
        token.prefix = secret.substring(0, PREFIX.length() + 4);
        return new Created(repository.save(token), secret);
    }

    public AgentToken update(String id, TokenRequest request) {
        AgentToken token = repository.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Agent token not found"));
        if (request.name() != null) token.name = name(request.name());
        if (request.enabled() != null) token.enabled = request.enabled();
        return repository.save(token);
    }

    public void delete(String id) {
        if (!repository.existsById(id)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Agent token not found");
        repository.deleteById(id);
    }

    /** The enabled token matching the bearer secret, or null. Records when it was last used, at most once a minute. */
    public AgentToken authenticate(String secret) {
        if (secret == null || secret.length() < 16 || secret.length() > 200) return null;
        AgentToken token = repository.findByTokenHash(hash(secret)).orElse(null);
        if (token == null || !token.enabled) return null;
        Instant now = Instant.now();
        if (token.lastUsedAt == null || token.lastUsedAt.isBefore(now.minus(TOUCH_INTERVAL))) repository.touch(token.id, now);
        return token;
    }

    private static String name(String name) {
        String value = name == null ? "" : name.trim();
        if (value.isEmpty()) throw new IllegalArgumentException("Give the token a name, e.g. the application that will use it");
        if (value.length() > 120) throw new IllegalArgumentException("Token name must not exceed 120 characters");
        return value;
    }

    public static String hash(String secret) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
