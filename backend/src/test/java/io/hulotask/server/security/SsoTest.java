package io.hulotask.server.security;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.hulotask.server.workflow.Flow;
import jakarta.servlet.http.Cookie;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.util.UriComponentsBuilder;

/** Single sign-on against a fake OpenID Connect provider. */
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:sso;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000"})
@AutoConfigureMockMvc
class SsoTest {
    static HttpServer idp;
    static String issuer;
    /** Claims of the next ID token; the nonce is copied from the authorization request. */
    static final AtomicReference<Map<String, Object>> claims = new AtomicReference<>();
    static final AtomicReference<String> lastTokenRequest = new AtomicReference<>();

    @Autowired MockMvc mvc;
    @Autowired Users users;
    @Autowired Sso sso;
    @Autowired ObjectMapper json;

    @DynamicPropertySource
    static void provider(DynamicPropertyRegistry registry) throws Exception {
        idp = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        issuer = "http://127.0.0.1:" + idp.getAddress().getPort() + "/realm";
        ObjectMapper mapper = new ObjectMapper();
        idp.createContext("/realm/.well-known/openid-configuration", x -> {
            byte[] body = mapper.writeValueAsBytes(Map.of("issuer", issuer, "authorization_endpoint", issuer + "/authorize", "token_endpoint", issuer + "/token",
                    "token_endpoint_auth_methods_supported", List.of("client_secret_post")));
            x.getResponseHeaders().add("Content-Type", "application/json");
            x.sendResponseHeaders(200, body.length);
            x.getResponseBody().write(body);
            x.close();
        });
        idp.createContext("/realm/token", x -> {
            String form = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            lastTokenRequest.set(form);
            boolean ok = form.contains("code=good-code") && form.contains("client_secret=s3cret") && form.contains("code_verifier=");
            String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(mapper.writeValueAsBytes(claims.get()));
            byte[] body = ok ? mapper.writeValueAsBytes(Map.of("id_token", "eyJhbGciOiJSUzI1NiJ9." + payload + ".c2ln", "access_token", "x", "token_type", "Bearer"))
                    : "{\"error\":\"invalid_grant\"}".getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("Content-Type", "application/json");
            x.sendResponseHeaders(ok ? 200 : 400, body.length);
            x.getResponseBody().write(body);
            x.close();
        });
        idp.start();
        registry.add("hulotask.oidc.enabled", () -> "true");
        registry.add("hulotask.oidc.issuer", () -> issuer);
        registry.add("hulotask.oidc.client-id", () -> "hulotask");
        registry.add("hulotask.oidc.client-secret", () -> "s3cret");
        registry.add("hulotask.oidc.label", () -> "Entra ID");
        registry.add("hulotask.oidc.super-admin-values", () -> "Hulotask.SuperAdmin");
        registry.add("hulotask.oidc.admin-values", () -> "Hulotask.Admin");
        registry.add("hulotask.oidc.writer-values", () -> "Hulotask.Writer");
        registry.add("hulotask.oidc.run-values", () -> "Hulotask.Run");
        registry.add("hulotask.oidc.allowed-domains", () -> "acme.com");
    }

    @AfterAll static void stop() { idp.stop(0); }

    private record Flow(String state, String nonce, Cookie binding) {}

    private Flow start() throws Exception {
        var response = mvc.perform(get("/api/auth/sso/login")).andExpect(status().isFound()).andReturn().getResponse();
        String location = response.getHeader("Location");
        assertThat(location).startsWith(issuer + "/authorize?").contains("code_challenge_method=S256", "client_id=hulotask", "scope=openid");
        var params = UriComponentsBuilder.fromUriString(location).build().getQueryParams();
        assertThat(URLDecoder.decode(params.getFirst("redirect_uri"), StandardCharsets.UTF_8)).endsWith("/api/auth/sso/callback");
        String cookie = response.getHeader("Set-Cookie");
        assertThat(cookie).contains("HULOTASK_SSO=", "HttpOnly", "SameSite=Lax");
        return new Flow(URLDecoder.decode(params.getFirst("state"), StandardCharsets.UTF_8), URLDecoder.decode(params.getFirst("nonce"), StandardCharsets.UTF_8),
                new Cookie("HULOTASK_SSO", cookie.substring("HULOTASK_SSO=".length()).split(";", 2)[0]));
    }

    private Map<String, Object> token(String nonce, String username, Object roles) {
        Map<String, Object> c = new HashMap<>(Map.of("iss", issuer, "aud", "hulotask", "sub", UUID.randomUUID().toString(), "exp", Instant.now().getEpochSecond() + 300,
                "nonce", nonce, "preferred_username", username, "email", username, "name", "Jane Doe"));
        if (roles != null) c.put("roles", roles);
        return c;
    }

    private String callback(Flow flow, String code) throws Exception {
        return mvc.perform(get("/api/auth/sso/callback").param("code", code).param("state", flow.state()).cookie(flow.binding()))
                .andExpect(status().isFound()).andReturn().getResponse().getHeader("Location") ;
    }

    @Test void mapsProviderValuesToRoles() {
        java.util.function.Function<String, Role> role = value -> sso.role(json.valueToTree(Map.of("roles", List.of(value, "Hulotask.Run"))));
        assertThat(role.apply("Hulotask.SuperAdmin")).isEqualTo(Role.SUPER_ADMIN);
        assertThat(role.apply("Hulotask.Admin")).isEqualTo(Role.ADMIN);
        assertThat(role.apply("Hulotask.Writer")).isEqualTo(Role.WRITER);
        assertThat(role.apply("Other")).isEqualTo(Role.RUN);
    }

    @Test void configIsPublic() throws Exception {
        mvc.perform(get("/api/auth/config")).andExpect(status().isOk()).andExpect(jsonPath("$.sso").value(true)).andExpect(jsonPath("$.ssoLabel").value("Entra ID"));
    }

    @Test void createsAccountFromRoleAndOpensSession() throws Exception {
        String name = "jane." + UUID.randomUUID().toString().substring(0, 8) + "@acme.com";
        Flow flow = start();
        claims.set(token(flow.nonce(), name.toUpperCase(Locale.ROOT), List.of("Other", "Hulotask.Run")));
        var response = mvc.perform(get("/api/auth/sso/callback").param("code", "good-code").param("state", flow.state()).cookie(flow.binding()))
                .andExpect(status().isFound()).andExpect(header().string("Location", "/")).andReturn().getResponse();
        String session = response.getHeaders("Set-Cookie").stream().filter(h -> h.startsWith("HULOTASK_SESSION=")).findFirst().orElseThrow();
        assertThat(session).contains("HttpOnly", "SameSite=Strict");
        Cookie cookie = new Cookie("HULOTASK_SESSION", session.substring("HULOTASK_SESSION=".length()).split(";", 2)[0]);
        mvc.perform(get("/api/auth/me").cookie(cookie)).andExpect(status().isOk()).andExpect(jsonPath("$.username").value(name))
                .andExpect(jsonPath("$.role").value("RUN")).andExpect(jsonPath("$.displayName").value("Jane Doe"));
        assertThat(lastTokenRequest.get()).contains("client_id=hulotask");
        // The state is single-use.
        assertThat(callback(flow, "good-code")).contains("sso_error=");
    }

    @Test void separatesSuperAdministratorsFromNamespaceAdministrators() throws Exception {
        String suffix = "." + UUID.randomUUID().toString().substring(0, 8) + "@acme.com";
        Flow flow = start();
        claims.set(token(flow.nonce(), "admin" + suffix, List.of("Hulotask.Admin")));
        assertThat(callback(flow, "good-code")).isEqualTo("/");
        AppUser admin = users.repository.findById("admin" + suffix).orElseThrow();
        assertThat(admin.role).isNotEqualTo(Role.SUPER_ADMIN);
        assertThat(Access.canAdminNamespace(admin, "default")).isTrue();
        assertThat(Access.allows(admin, "default.any", true, Role.RUN)).isTrue();

        flow = start();
        claims.set(token(flow.nonce(), "root" + suffix, List.of("Hulotask.Admin", "Hulotask.SuperAdmin")));
        assertThat(callback(flow, "good-code")).isEqualTo("/");
        assertThat(users.repository.findById("root" + suffix).orElseThrow().role).isEqualTo(Role.SUPER_ADMIN);
    }

    @Test void existingAccountSignsInWithoutRole() throws Exception {
        String name = "bob." + UUID.randomUUID().toString().substring(0, 8) + "@acme.com";
        users.save(new Users.UserRequest(name, "Bob", "test-password-long", Role.READER, true, null), false);
        Flow flow = start();
        claims.set(token(flow.nonce(), name, null));
        assertThat(callback(flow, "good-code")).isEqualTo("/");
    }

    @Test void refusesUnknownPersonWithoutRole() throws Exception {
        Flow flow = start();
        claims.set(token(flow.nonce(), "nobody@acme.com", List.of("Other")));
        assertThat(URLDecoder.decode(callback(flow, "good-code"), StandardCharsets.UTF_8)).contains("No Hulotask account exists for nobody@acme.com");
        assertThat(users.repository.findById("nobody@acme.com")).isEmpty();
    }

    @Test void refusesOtherDomainsWrongNonceAudienceAndBinding() throws Exception {
        Flow flow = start();
        claims.set(token(flow.nonce(), "eve@evil.com", List.of("Hulotask.Admin")));
        assertThat(URLDecoder.decode(callback(flow, "good-code"), StandardCharsets.UTF_8)).contains("not allowed");

        flow = start();
        claims.set(token("another-nonce", "eve@acme.com", List.of("Hulotask.Admin")));
        assertThat(URLDecoder.decode(callback(flow, "good-code"), StandardCharsets.UTF_8)).contains("does not match");

        flow = start();
        Map<String, Object> c = token(flow.nonce(), "eve@acme.com", List.of("Hulotask.Admin"));
        c.put("aud", "someone-else");
        claims.set(c);
        assertThat(URLDecoder.decode(callback(flow, "good-code"), StandardCharsets.UTF_8)).contains("another application");

        flow = start();
        claims.set(token(flow.nonce(), "eve@acme.com", List.of("Hulotask.Admin")));
        String location = mvc.perform(get("/api/auth/sso/callback").param("code", "good-code").param("state", flow.state()).cookie(new Cookie("HULOTASK_SSO", "forged")))
                .andExpect(status().isFound()).andReturn().getResponse().getHeader("Location");
        assertThat(URLDecoder.decode(location, StandardCharsets.UTF_8)).contains("another browser");

        flow = start();
        assertThat(URLDecoder.decode(callback(flow, "bad-code"), StandardCharsets.UTF_8)).contains("invalid_grant");
        assertThat(users.repository.findById("eve@acme.com")).isEmpty();
    }
}
