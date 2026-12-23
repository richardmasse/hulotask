package io.hulotask.server.security;

import io.hulotask.server.namespace.NamespaceRepository;
import io.hulotask.server.namespace.Namespaces;
import jakarta.servlet.http.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.password.*;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class Users {
    final UserRepository repository;
    final SessionRepository sessions;
    private final NamespaceRepository namespaces;
    private final PasswordEncoder passwords = Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    private final String bootstrapPassword;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Attempts> attempts = new ConcurrentHashMap<>();
    private final String dummyHash;

    public record UserRequest(String username, String displayName, String password, Role role, Boolean enabled,
                              Map<String, ResourceGrant> grants) {
    }

    private record Attempts(int count, Instant since) {
    }

    /**
     * Letters, digits, dots, underscores, hyphens and @ (single sign-on accounts are often e-mail addresses).
     */
    public static final String USERNAME = "[a-zA-Z0-9_.@-]{1,80}";

    public Users(UserRepository repository, SessionRepository sessions, NamespaceRepository namespaces, @Value("${hulotask.admin-password}") String bootstrapPassword) {
        this.repository = repository;
        this.sessions = sessions;
        this.namespaces = namespaces;
        this.bootstrapPassword = bootstrapPassword;
        dummyHash = passwords.encode(UUID.randomUUID().toString());
    }

    @EventListener(ApplicationReadyEvent.class)
    public synchronized void bootstrap() {
        if (repository.count() == 0)
            save(new UserRequest("admin", "Administrator", bootstrapPassword, Role.SUPER_ADMIN, true, Map.of()), false);
    }

    public synchronized AppUser save(UserRequest input, boolean update) {
        if (input.username() == null || !input.username().matches(USERNAME))
            throw new IllegalArgumentException("Username must contain 1–80 letters, digits, dots, underscores, hyphens or @");
        AppUser previous = repository.findById(input.username()).orElse(null);
        if (update && previous == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found");
        if (!update && previous != null)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Username already exists");
        if (input.role() == null || input.role() == Role.NONE || input.role() == Role.ADMIN)
            throw new IllegalArgumentException("Choose SUPER_ADMIN, WRITER, RUN or READER; ADMIN is granted on namespaces");
        boolean enabled = input.enabled() == null || input.enabled();
        if (previous != null && previous.enabled && previous.role == Role.SUPER_ADMIN && (!enabled || input.role() != Role.SUPER_ADMIN) && repository.findAll().stream().filter(u -> u.enabled && u.role == Role.SUPER_ADMIN).count() <= 1)
            throw new IllegalArgumentException("Keep at least one enabled super administrator");
        if (input.displayName() == null || input.displayName().isBlank() || input.displayName().length() > 120)
            throw new IllegalArgumentException("Display name is required (maximum 120 characters)");
        Map<String, ResourceGrant> grants = input.grants() != null ? input.grants()
                : input.role() == Role.SUPER_ADMIN ? Map.of() : Map.of("*", ResourceGrant.of(input.role()));
        if (grants.size() > 200 || grants.entrySet().stream().anyMatch(e -> !e.getKey().matches("\\*|" + Namespaces.NAME + "\\.\\*|" + Namespaces.REF) || e.getValue() == null))
            throw new IllegalArgumentException("Invalid resource grants");
        Map<String, ResourceGrant> checked = new HashMap<>();
        for (var e : grants.entrySet())
            checked.put(e.getKey().equals("*") || e.getKey().endsWith(".*") ? e.getKey() : Namespaces.qualify(e.getKey(), Namespaces.DEFAULT), e.getValue().checked(e.getKey()));
        // A namespace scope (finance.*) must name an existing namespace; a grant the user already holds on a deleted namespace is kept.
        for (String key : grants.keySet())
            if (key.endsWith(".*") && !(previous != null && previous.grants.containsKey(key)) && !namespaces.existsById(key.substring(0, key.length() - 2)))
                throw new IllegalArgumentException("Unknown namespace: " + key.substring(0, key.length() - 2));
        AppUser user = previous == null ? new AppUser() : previous;
        if (previous == null || (input.password() != null && !input.password().isEmpty())) {
            if (input.password() == null || input.password().length() < 12 || input.password().length() > 256)
                throw new IllegalArgumentException("Password must contain 12–256 characters");
            user.passwordHash = passwords.encode(input.password());
        }
        user.username = input.username();
        user.displayName = input.displayName();
        user.role = input.role();
        user.enabled = enabled;
        user.grants = checked;
        AppUser result = repository.save(user);
        sessions.deleteByUsername(user.username);
        return result;
    }

    public AppUser login(String username, String password, String remote, HttpServletResponse response, boolean secure) {
        if (username == null || password == null || username.length() > 80 || password.length() > 256)
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid username or password");
        synchronized (attempts) {
            Instant now = Instant.now();
            attempts.entrySet().removeIf(e -> e.getValue().since().isBefore(now.minusSeconds(900)));
            Attempts old = attempts.getOrDefault(remote, new Attempts(0, now));
            if (old.count() >= 10 || (attempts.size() >= 10000 && !attempts.containsKey(remote)))
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many sign-in attempts; retry after 15 minutes");
            attempts.put(remote, new Attempts(old.count() + 1, old.since()));
        }
        AppUser user = repository.findById(username).orElse(null);
        boolean matches = passwords.matches(password, user == null ? dummyHash : user.passwordHash);
        if (user == null || !user.enabled || !matches)
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid username or password");
        attempts.remove(remote);
        return openSession(user, response, secure);
    }

    /**
     * Starts an 8-hour console session (password or single sign-on).
     */
    public AppUser openSession(AppUser user, HttpServletResponse response, boolean secure) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        UserSession session = new UserSession();
        session.tokenHash = hash(token);
        session.username = user.username;
        session.expiresAt = Instant.now().plusSeconds(28800);
        sessions.save(session);
        cookie(response, token, 28800, secure);
        return user;
    }

    /**
     * Creates the account of a person signing in with single sign-on: a random password nobody knows, so only SSO (or a reset by an administrator) opens it.
     * ADMIN is not an account role: it becomes the administrator grant on every namespace.
     */
    public AppUser provision(String username, String displayName, Role role) {
        byte[] bytes = new byte[48];
        random.nextBytes(bytes);
        Map<String, ResourceGrant> grants = role == Role.ADMIN ? Map.of("*", ResourceGrant.of(Role.ADMIN)) : null;
        return save(new UserRequest(username, displayName, Base64.getUrlEncoder().withoutPadding().encodeToString(bytes), role == Role.ADMIN ? Role.READER : role, true, grants), false);
    }

    public AppUser authenticate(String token) {
        if (token == null || token.length() > 100) return null;
        UserSession session = sessions.findById(hash(token)).orElse(null);
        if (session == null || session.expiresAt.isBefore(Instant.now())) return null;
        return repository.findById(session.username).filter(u -> u.enabled).orElse(null);
    }

    public void logout(HttpServletRequest request, HttpServletResponse response) {
        String token = token(request);
        if (token != null) sessions.deleteById(hash(token));
        cookie(response, "", 0, request.isSecure());
    }

    public static String token(HttpServletRequest request) {
        if (request.getCookies() != null) for (Cookie cookie : request.getCookies())
            if (cookie.getName().equals("HULOTASK_SESSION")) return cookie.getValue();
        return null;
    }

    private void cookie(HttpServletResponse response, String token, int age, boolean secure) {
        response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from("HULOTASK_SESSION", token).httpOnly(true).secure(secure).sameSite("Strict").path("/api").maxAge(age).build().toString());
    }

    private String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Scheduled(fixedDelay = 3600000)
    public void expire() {
        sessions.deleteByExpiresAtBefore(Instant.now());
    }
}
