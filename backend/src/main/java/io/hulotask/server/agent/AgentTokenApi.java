package io.hulotask.server.agent;

import io.hulotask.server.security.Access;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/** Agent tokens, for super administrators. The secret is returned once, by the creation call. */
@RestController @RequestMapping("/api/agent-tokens")
public class AgentTokenApi {
    private final AgentTokens tokens;
    private final Access access;

    public AgentTokenApi(AgentTokens tokens, Access access) { this.tokens = tokens; this.access = access; }

    @GetMapping public List<AgentToken> list() { access.requireAdmin(); return tokens.list(); }

    @PostMapping @ResponseStatus(HttpStatus.CREATED)
    public AgentTokens.Created create(@RequestBody AgentTokens.TokenRequest request) {
        access.requireAdmin();
        return tokens.create(request.name(), access.user().username);
    }

    @PostMapping("/{id}/renew") public AgentTokens.Created renew(@PathVariable String id) {
        access.requireAdmin();
        return tokens.renew(id);
    }

    @PutMapping("/{id}") public AgentToken update(@PathVariable String id, @RequestBody AgentTokens.TokenRequest request) {
        access.requireAdmin();
        return tokens.update(id, request);
    }

    @DeleteMapping("/{id}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String id) { access.requireAdmin(); tokens.delete(id); }
}
