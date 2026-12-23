package io.hulotask.server.security;

import io.hulotask.protocol.AgentProtocol;
import io.hulotask.server.agent.AgentToken;
import io.hulotask.server.agent.AgentTokens;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates every /api request: agents with a bearer token on the agent protocol, people with a
 * session cookie, and machines with the administrator API key.
 */
@Component
public class ApiKeyFilter extends OncePerRequestFilter {
    private static final Set<String> SAFE = Set.of("GET", "HEAD", "OPTIONS");
    private final byte[] key;
    private final AgentTokens agentTokens;
    private final Users users;

    public ApiKeyFilter(@Value("${hulotask.api-key}") String key, AgentTokens agentTokens, Users users) {
        if (key.length() < 16) throw new IllegalArgumentException("API key must contain at least 16 characters");
        this.key = key.getBytes(StandardCharsets.UTF_8);
        this.agentTokens = agentTokens;
        this.users = users;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        String path = request.getRequestURI();
        if (path.startsWith(AgentProtocol.BASE_PATH + "/")) {
            String version = request.getHeader(AgentProtocol.VERSION_HEADER);
            if (version != null && !version.equals(AgentProtocol.VERSION)) { reject(response, 400, "Unsupported agent protocol version " + version); return; }
            String header = request.getHeader("Authorization");
            AgentToken token = header != null && header.startsWith("Bearer ") ? agentTokens.authenticate(header.substring(7).trim()) : null;
            if (token == null) {
                reject(response, 401, "A valid agent token is required");
                return;
            }
            request.setAttribute("hulotask.agent", Boolean.TRUE);
            request.setAttribute("hulotask.agentToken", token.id);
            chain.doFilter(request, response);
            return;
        }
        if (path.startsWith("/api/")) {
            String supplied = request.getHeader("X-API-Key");
            boolean machine = supplied != null && MessageDigest.isEqual(key, supplied.getBytes(StandardCharsets.UTF_8));
            boolean mutation = !SAFE.contains(request.getMethod());
            if (!machine && mutation && !"hulotask-console".equals(request.getHeader("X-Requested-With"))) {
                reject(response, 403, "X-Requested-With: hulotask-console is required for session mutations");
                return;
            }
            if (path.equals("/api/auth/login") && request.getMethod().equals("POST")) { chain.doFilter(request, response); return; }
            // Single sign-on: the sign-in screen asks whether it is offered, then the browser follows the provider's redirects.
            if (request.getMethod().equals("GET") && (path.equals("/api/auth/config") || path.equals("/api/auth/sso/login") || path.equals("/api/auth/sso/callback"))) { chain.doFilter(request, response); return; }
            AppUser user;
            if (machine) {
                user = new AppUser();
                user.username = "api-key";
                user.displayName = "API administrator";
                user.role = Role.SUPER_ADMIN;
            } else {
                user = users.authenticate(Users.token(request));
            }
            if (user == null) { reject(response, 401, "Sign in or supply a valid X-API-Key"); return; }
            request.setAttribute("hulotask.user", user);
        }
        chain.doFilter(request, response);
    }

    /** SSE responses complete asynchronously; the user attribute set on the first dispatch remains. */
    @Override protected boolean shouldNotFilterAsyncDispatch() { return true; }

    private void reject(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.getWriter().write("{\"message\":\"" + message.replace("\"", "'") + "\"}");
    }
}
