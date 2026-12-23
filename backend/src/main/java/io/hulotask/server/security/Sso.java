package io.hulotask.server.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * Single sign-on with any OpenID Connect provider (Microsoft Entra ID, Google, Keycloak, Okta…): authorization code flow
 * with PKCE. The ID token comes straight from the provider's token endpoint over TLS, with the client secret, so it is
 * validated by its issuer, audience, expiry and nonce (OpenID Connect Core 3.1.3.7). On success, a regular Hulotask session
 * cookie is set, as with a password sign-in. Local accounts keep working.
 */
@RestController
@RequestMapping("/api/auth")
public class Sso {
    private static final Logger log = LoggerFactory.getLogger(Sso.class);
    private static final String COOKIE = "HULOTASK_SSO";
    private static final String CALLBACK = "/api/auth/sso/callback";
    private static final Duration PENDING_TTL = Duration.ofMinutes(10);

    public record Config(boolean sso, String ssoLabel) {}
    private record Pending(String binding, String nonce, String verifier, String redirectUri, Instant expires) {}
    private record Provider(String issuer, String authorization, String token, boolean basicAuth) {}

    private final Users users;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NORMAL).build();
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private volatile Provider provider;

    private final boolean enabled;
    private final String issuer, clientId, clientSecret, redirectUri, scopes, label, usernameClaim, nameClaim, rolesClaim, postLogin;
    private final Set<String> superAdminValues, adminValues, writerValues, runValues, readerValues, domains;
    private final Role defaultRole;

    public Sso(Users users, ObjectMapper json,
               @Value("${hulotask.oidc.enabled}") boolean enabled,
               @Value("${hulotask.oidc.issuer}") String issuer,
               @Value("${hulotask.oidc.client-id}") String clientId,
               @Value("${hulotask.oidc.client-secret}") String clientSecret,
               @Value("${hulotask.oidc.redirect-uri}") String redirectUri,
               @Value("${hulotask.oidc.scopes}") String scopes,
               @Value("${hulotask.oidc.label}") String label,
               @Value("${hulotask.oidc.username-claim}") String usernameClaim,
               @Value("${hulotask.oidc.name-claim}") String nameClaim,
               @Value("${hulotask.oidc.roles-claim}") String rolesClaim,
               @Value("${hulotask.oidc.super-admin-values}") String superAdminValues,
               @Value("${hulotask.oidc.admin-values}") String adminValues,
               @Value("${hulotask.oidc.writer-values}") String writerValues,
               @Value("${hulotask.oidc.run-values}") String runValues,
               @Value("${hulotask.oidc.reader-values}") String readerValues,
               @Value("${hulotask.oidc.default-role}") String defaultRole,
               @Value("${hulotask.oidc.allowed-domains}") String domains,
               @Value("${hulotask.oidc.post-login-url}") String postLogin) {
        this.users = users;
        this.json = json;
        this.enabled = enabled;
        this.issuer = issuer.trim().replaceAll("/+$", "");
        this.clientId = clientId.trim();
        this.clientSecret = clientSecret;
        this.redirectUri = redirectUri.trim();
        this.scopes = scopes.contains("openid") ? scopes.trim() : ("openid " + scopes).trim();
        this.label = label.isBlank() ? "SSO" : label.trim();
        this.usernameClaim = usernameClaim.trim();
        this.nameClaim = nameClaim.trim();
        this.rolesClaim = rolesClaim.trim();
        this.superAdminValues = list(superAdminValues);
        this.adminValues = list(adminValues);
        this.writerValues = list(writerValues);
        this.runValues = list(runValues);
        this.readerValues = list(readerValues);
        this.defaultRole = Role.valueOf(defaultRole.trim().toUpperCase(Locale.ROOT));
        this.domains = list(domains.toLowerCase(Locale.ROOT));
        this.postLogin = postLogin.isBlank() ? "/" : postLogin.trim();
        if (enabled) {
            if (this.issuer.isEmpty() || this.clientId.isEmpty()) throw new IllegalArgumentException("HULOTASK_OIDC_ISSUER and HULOTASK_OIDC_CLIENT_ID are required when HULOTASK_OIDC_ENABLED is true");
            if (!this.issuer.startsWith("https://") && !this.issuer.startsWith("http://localhost") && !this.issuer.startsWith("http://127.0.0.1"))
                throw new IllegalArgumentException("HULOTASK_OIDC_ISSUER must use https");
            if (!this.postLogin.startsWith("/") || this.postLogin.startsWith("//")) throw new IllegalArgumentException("HULOTASK_OIDC_POST_LOGIN_URL must be a path such as /");
        }
    }

    /** Public: tells the sign-in screen whether to offer single sign-on. */
    @GetMapping("/config")
    public Config config() { return new Config(enabled, label); }

    @GetMapping("/sso/login")
    public ResponseEntity<Void> login(HttpServletRequest request) {
        if (!enabled) return failure("Single sign-on is not enabled");
        Provider p;
        try { p = provider(); } catch (Exception e) {
            log.warn("OpenID Connect discovery failed for {}", issuer, e);
            return failure("The identity provider cannot be reached");
        }
        Instant now = Instant.now();
        pending.values().removeIf(x -> x.expires().isBefore(now));
        if (pending.size() >= 10_000) return failure("Too many sign-ins in progress; retry in a few minutes");
        String state = randomToken(), binding = randomToken(), nonce = randomToken(), verifier = randomToken();
        String callback = redirectUri.isEmpty() ? ServletUriComponentsBuilder.fromContextPath(request).path(CALLBACK).toUriString() : redirectUri;
        pending.put(state, new Pending(binding, nonce, verifier, callback, now.plus(PENDING_TTL)));
        String url = p.authorization() + (p.authorization().contains("?") ? "&" : "?")
                + "response_type=code&client_id=" + enc(clientId) + "&redirect_uri=" + enc(callback) + "&scope=" + enc(scopes)
                + "&state=" + enc(state) + "&nonce=" + enc(nonce) + "&code_challenge=" + enc(challenge(verifier)) + "&code_challenge_method=S256";
        ResponseCookie cookie = ResponseCookie.from(COOKIE, binding).httpOnly(true).secure(request.isSecure()).sameSite("Lax")
                .path("/api/auth/sso").maxAge(PENDING_TTL).build();
        return ResponseEntity.status(HttpStatus.FOUND).header(HttpHeaders.SET_COOKIE, cookie.toString()).location(URI.create(url)).build();
    }

    @GetMapping("/sso/callback")
    public ResponseEntity<Void> callback(@RequestParam(required = false) String code, @RequestParam(required = false) String state,
                                         @RequestParam(required = false) String error, @RequestParam(name = "error_description", required = false) String description,
                                         HttpServletRequest request, HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(COOKIE, "").httpOnly(true).secure(request.isSecure()).sameSite("Lax").path("/api/auth/sso").maxAge(0).build().toString());
        if (!enabled) return failure("Single sign-on is not enabled");
        Pending flow = state == null ? null : pending.remove(state);
        String binding = null;
        if (request.getCookies() != null) for (Cookie c : request.getCookies()) if (c.getName().equals(COOKIE)) binding = c.getValue();
        if (flow == null || flow.expires().isBefore(Instant.now()) || binding == null || !MessageDigest.isEqual(flow.binding().getBytes(StandardCharsets.UTF_8), binding.getBytes(StandardCharsets.UTF_8)))
            return failure("The sign-in expired or was started in another browser; try again");
        if (error != null) {
            log.info("Identity provider refused the sign-in: {} {}", error, description);
            return failure("The identity provider refused the sign-in (" + error + ")");
        }
        if (code == null || code.isEmpty()) return failure("The identity provider returned no authorization code");
        JsonNode claims;
        try { claims = exchange(code, flow); } catch (SsoException e) {
            log.warn("Single sign-on failed: {}", e.getMessage());
            return failure(e.getMessage());
        } catch (Exception e) {
            log.warn("Single sign-on failed", e);
            return failure("The identity provider cannot be reached");
        }
        try {
            AppUser user = user(claims);
            users.openSession(user, response, request.isSecure());
            log.info("Single sign-on of {}", user.username);
            return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(postLogin)).build();
        } catch (SsoException e) {
            log.info("Single sign-on refused: {}", e.getMessage());
            return failure(e.getMessage());
        } catch (RuntimeException e) {
            log.warn("Single sign-on account creation failed", e);
            return failure("Your Hulotask account could not be created; retry or ask an administrator");
        }
    }

    /** Finds the Hulotask account of the signed-in person, creating it when a role applies. */
    AppUser user(JsonNode claims) {
        String username = text(claims, usernameClaim);
        if (username == null && !usernameClaim.equals("email")) username = text(claims, "email");
        if (username == null) throw new SsoException("The identity token has no " + usernameClaim + " claim");
        username = username.trim().toLowerCase(Locale.ROOT);
        if (!domains.isEmpty()) {
            String email = Optional.ofNullable(text(claims, "email")).orElse(username).toLowerCase(Locale.ROOT);
            int at = email.lastIndexOf('@');
            if (at < 0 || !domains.contains(email.substring(at + 1))) throw new SsoException("Your organization is not allowed to sign in to Hulotask");
        }
        if (!username.matches(Users.USERNAME)) throw new SsoException("The identity provider's user name cannot be used as a Hulotask user name: " + username);
        AppUser existing = users.repository.findById(username).orElse(null);
        if (existing != null) {
            if (!existing.enabled) throw new SsoException("Your Hulotask account is disabled");
            return existing;
        }
        Role role = role(claims);
        if (role == Role.NONE) throw new SsoException("No Hulotask account exists for " + username + "; ask an administrator for access");
        String name = Optional.ofNullable(text(claims, nameClaim)).filter(n -> !n.isBlank()).orElse(username);
        if (name.length() > 120) name = name.substring(0, 120);
        return users.provision(username, name, role);
    }

    /** Highest role whose provider values (groups, app roles…) the person holds, else the default role. */
    Role role(JsonNode claims) {
        Set<String> held = new HashSet<>();
        JsonNode node = rolesClaim.isEmpty() ? null : claims.path(rolesClaim);
        if (node != null && node.isArray()) node.forEach(v -> held.add(v.asText()));
        else if (node != null && node.isTextual()) held.addAll(Arrays.asList(node.asText().split("[ ,]+")));
        if (held.stream().anyMatch(superAdminValues::contains)) return Role.SUPER_ADMIN;
        if (held.stream().anyMatch(adminValues::contains)) return Role.ADMIN;
        if (held.stream().anyMatch(writerValues::contains)) return Role.WRITER;
        if (held.stream().anyMatch(runValues::contains)) return Role.RUN;
        if (held.stream().anyMatch(readerValues::contains)) return Role.READER;
        return defaultRole;
    }

    private JsonNode exchange(String code, Pending flow) throws IOException, InterruptedException {
        Provider p = provider();
        StringBuilder form = new StringBuilder("grant_type=authorization_code&code=").append(enc(code))
                .append("&redirect_uri=").append(enc(flow.redirectUri())).append("&code_verifier=").append(enc(flow.verifier()));
        HttpRequest.Builder post = HttpRequest.newBuilder(URI.create(p.token())).timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/x-www-form-urlencoded").header("Accept", "application/json");
        if (p.basicAuth()) post.header("Authorization", "Basic " + Base64.getEncoder().encodeToString((enc(clientId) + ":" + enc(clientSecret)).getBytes(StandardCharsets.UTF_8)));
        else form.append("&client_id=").append(enc(clientId)).append("&client_secret=").append(enc(clientSecret));
        HttpResponse<String> reply = http.send(post.POST(HttpRequest.BodyPublishers.ofString(form.toString())).build(), HttpResponse.BodyHandlers.ofString());
        JsonNode body = json.readTree(reply.body().isBlank() ? "{}" : reply.body());
        if (reply.statusCode() != 200) {
            log.warn("Token endpoint answered {}: {} {}", reply.statusCode(), body.path("error").asText(), body.path("error_description").asText());
            throw new SsoException("The identity provider refused the authorization code (" + body.path("error").asText("HTTP " + reply.statusCode()) + ")");
        }
        String idToken = body.path("id_token").asText(null);
        if (idToken == null) throw new SsoException("The identity provider returned no ID token; check that the openid scope is allowed");
        return validate(idToken, flow.nonce(), p.issuer());
    }

    JsonNode validate(String idToken, String nonce, String expectedIssuer) throws IOException {
        String[] parts = idToken.split("\\.");
        if (parts.length != 3) throw new SsoException("The ID token is malformed");
        JsonNode claims = json.readTree(Base64.getUrlDecoder().decode(parts[1]));
        if (!expectedIssuer.equals(claims.path("iss").asText())) throw new SsoException("The ID token comes from another issuer");
        JsonNode aud = claims.path("aud");
        boolean audience = aud.isArray() ? containsText(aud, clientId) : clientId.equals(aud.asText());
        if (!audience) throw new SsoException("The ID token was issued for another application");
        if (aud.isArray() && aud.size() > 1 && claims.hasNonNull("azp") && !clientId.equals(claims.path("azp").asText())) throw new SsoException("The ID token was issued for another application");
        long now = Instant.now().getEpochSecond();
        if (!claims.path("exp").canConvertToLong() || claims.path("exp").asLong() < now - 60) throw new SsoException("The ID token has expired");
        if (!nonce.equals(claims.path("nonce").asText())) throw new SsoException("The ID token does not match this sign-in");
        return claims;
    }

    private Provider provider() throws IOException, InterruptedException {
        Provider p = provider;
        if (p != null) return p;
        HttpResponse<String> reply = http.send(HttpRequest.newBuilder(URI.create(issuer + "/.well-known/openid-configuration")).timeout(Duration.ofSeconds(10)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        if (reply.statusCode() != 200) throw new IOException("Discovery answered HTTP " + reply.statusCode());
        JsonNode doc = json.readTree(reply.body());
        String discovered = doc.path("issuer").asText("").replaceAll("/+$", "");
        if (!discovered.equals(issuer)) throw new IOException("Discovery issuer " + discovered + " differs from HULOTASK_OIDC_ISSUER " + issuer);
        JsonNode methods = doc.path("token_endpoint_auth_methods_supported");
        boolean basic = !methods.isArray() || containsText(methods, "client_secret_basic") || !containsText(methods, "client_secret_post");
        p = new Provider(doc.path("issuer").asText(), doc.path("authorization_endpoint").asText(), doc.path("token_endpoint").asText(), basic);
        if (p.authorization().isEmpty() || p.token().isEmpty()) throw new IOException("Discovery document lacks the authorization or token endpoint");
        provider = p;
        return p;
    }

    private ResponseEntity<Void> failure(String message) {
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(postLogin + (postLogin.contains("?") ? "&" : "?") + "sso_error=" + enc(message))).build();
    }

    private static boolean containsText(JsonNode array, String value) {
        for (JsonNode v : array) if (value.equals(v.asText())) return true;
        return false;
    }

    private static String text(JsonNode claims, String name) {
        JsonNode v = claims.path(name);
        return v.isTextual() && !v.asText().isBlank() ? v.asText() : null;
    }

    private static Set<String> list(String values) {
        Set<String> set = new HashSet<>();
        for (String v : values.split(",")) if (!v.isBlank()) set.add(v.trim());
        return set;
    }

    private String randomToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String challenge(String verifier) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private static String enc(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }

    static class SsoException extends RuntimeException { SsoException(String message) { super(message); } }
}
