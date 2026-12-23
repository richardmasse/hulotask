package io.hulotask.server.migration;

import io.hulotask.server.agent.AgentTokens;
import java.sql.*;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Agent tokens moved from HULOTASK_AGENT_TOKENS to the database: copies (hashed) the tokens configured when
 * upgrading, so that connected applications keep working. Runs once; afterwards the setting is ignored
 * and can be removed.
 */
@Component
public class V7__Import_agent_tokens extends BaseJavaMigration {
    private static final Logger log = LoggerFactory.getLogger(V7__Import_agent_tokens.class);
    private final String configured;

    public V7__Import_agent_tokens(@Value("${hulotask.agent-tokens:}") String configured) { this.configured = configured; }

    @Override public void migrate(Context context) throws Exception {
        List<String> tokens = Arrays.stream(configured.split(",")).map(String::trim).filter(t -> !t.isEmpty()).distinct().toList();
        if (tokens.isEmpty()) return;
        try (PreparedStatement insert = context.getConnection().prepareStatement(
                "insert into agent_token (id, name, token_hash, prefix, enabled, created_at, created_by) values (?, ?, ?, ?, ?, ?, ?)")) {
            int index = 0, imported = 0;
            for (String token : tokens) {
                index++;
                if (token.length() < 16) { log.warn("Agent token {} of HULOTASK_AGENT_TOKENS has fewer than 16 characters: not imported", index); continue; }
                if (token.equals("local-development-agent-token")) log.warn("The development agent token was imported: delete it from the console outside development");
                insert.setString(1, UUID.randomUUID().toString());
                insert.setString(2, tokens.size() == 1 ? "HULOTASK_AGENT_TOKENS" : "HULOTASK_AGENT_TOKENS #" + index);
                insert.setString(3, AgentTokens.hash(token));
                insert.setString(4, null); // revealing part of a configured token would weaken it
                insert.setBoolean(5, true);
                insert.setObject(6, OffsetDateTime.now(ZoneOffset.UTC));
                insert.setString(7, "migration");
                insert.executeUpdate();
                imported++;
            }
            if (imported > 0) log.info("{} agent token(s) imported from HULOTASK_AGENT_TOKENS. They are now managed from the console; the setting can be removed.", imported);
        }
    }
}
