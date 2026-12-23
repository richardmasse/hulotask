package io.hulotask.server.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.hulotask.protocol.AgentProtocol;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:agenttokens;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
        "hulotask.agent-tokens=imported-token-0123456789, imported-token-0123456789 ,short"})
@AutoConfigureMockMvc
class AgentTokensTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired AgentTokenRepository repository;

    private MockHttpServletRequestBuilder admin(MockHttpServletRequestBuilder request) { return request.header("X-API-Key", "local-development-key"); }

    private int agentCall(String token) throws Exception {
        return mvc.perform(post(AgentProtocol.BASE_PATH + "/heartbeat").header("Authorization", "Bearer " + token).contentType("application/json")
                .content("{\"instanceId\":\"unknown\",\"running\":[]}")).andReturn().getResponse().getStatus();
    }

    @Test void configuredTokenIsImportedOnceAndHashed() throws Exception {
        assertThat(repository.findAll()).singleElement().satisfies(token -> {
            assertThat(token.tokenHash).isEqualTo(AgentTokens.hash("imported-token-0123456789")).doesNotContain("imported");
            assertThat(token.prefix).isNull();
        });
        assertThat(agentCall("imported-token-0123456789")).isNotEqualTo(401);
        assertThat(agentCall("short")).isEqualTo(401);
    }

    @Test void adminCreatesDisablesAndDeletesTokens() throws Exception {
        String body = mvc.perform(admin(post("/api/agent-tokens")).contentType("application/json").content("{\"name\":\"billing\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.token.tokenHash").doesNotExist()).andReturn().getResponse().getContentAsString();
        JsonNode created = json.readTree(body);
        String id = created.at("/token/id").asText(), secret = created.get("secret").asText();
        assertThat(secret).startsWith(AgentTokens.PREFIX).hasSizeGreaterThan(40);
        assertThat(created.at("/token/prefix").asText()).isEqualTo(secret.substring(0, AgentTokens.PREFIX.length() + 4));
        assertThat(repository.findById(id).orElseThrow().tokenHash).isEqualTo(AgentTokens.hash(secret));

        mvc.perform(admin(get("/api/agent-tokens"))).andExpect(status().isOk()).andExpect(jsonPath("$[?(@.id=='" + id + "')].name").value("billing"))
                .andExpect(jsonPath("$[0].tokenHash").doesNotExist());
        assertThat(agentCall(secret)).isNotEqualTo(401);
        assertThat(repository.findById(id).orElseThrow().lastUsedAt).isNotNull();
        assertThat(agentCall(secret + "x")).isEqualTo(401);

        mvc.perform(admin(put("/api/agent-tokens/" + id)).contentType("application/json").content("{\"enabled\":false}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(false)).andExpect(jsonPath("$.name").value("billing"));
        assertThat(agentCall(secret)).isEqualTo(401);

        mvc.perform(admin(put("/api/agent-tokens/" + id)).contentType("application/json").content("{\"enabled\":true}")).andExpect(status().isOk());
        mvc.perform(admin(delete("/api/agent-tokens/" + id))).andExpect(status().isNoContent());
        assertThat(agentCall(secret)).isEqualTo(401);
        mvc.perform(admin(delete("/api/agent-tokens/" + id))).andExpect(status().isNotFound());
    }

    @Test void renewReplacesTheSecret() throws Exception {
        JsonNode created = json.readTree(mvc.perform(admin(post("/api/agent-tokens")).contentType("application/json").content("{\"name\":\"renewed\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        String id = created.at("/token/id").asText(), former = created.get("secret").asText();
        assertThat(agentCall(former)).isNotEqualTo(401);
        JsonNode renewed = json.readTree(mvc.perform(admin(post("/api/agent-tokens/" + id + "/renew")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.token.tokenHash").doesNotExist()).andReturn().getResponse().getContentAsString());
        String secret = renewed.get("secret").asText();
        assertThat(renewed.at("/token/id").asText()).isEqualTo(id);
        assertThat(renewed.at("/token/name").asText()).isEqualTo("renewed");
        assertThat(secret).startsWith(AgentTokens.PREFIX).isNotEqualTo(former);
        assertThat(agentCall(former)).isEqualTo(401);
        assertThat(agentCall(secret)).isNotEqualTo(401);
        mvc.perform(admin(post("/api/agent-tokens/unknown/renew"))).andExpect(status().isNotFound());
    }

    @Test void nameIsRequired() throws Exception {
        mvc.perform(admin(post("/api/agent-tokens")).contentType("application/json").content(json.writeValueAsString(Map.of("name", "  "))))
                .andExpect(status().isBadRequest());
    }

    @Test void onlyPlatformAdministratorsManageTokens() throws Exception {
        mvc.perform(get("/api/agent-tokens")).andExpect(status().isUnauthorized());
    }
}
