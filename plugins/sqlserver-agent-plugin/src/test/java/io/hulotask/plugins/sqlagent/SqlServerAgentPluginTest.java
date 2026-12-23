package io.hulotask.plugins.sqlagent;

import static org.assertj.core.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class SqlServerAgentPluginTest {
    private final SqlServerAgentPlugin plugin = new SqlServerAgentPlugin();

    private void configure() {
        plugin.configure(Map.of("connection.prod.url", "jdbc:sqlserver://sql01", "connection.prod.user", "u", "connection.prod.password", "p",
                "connection.prod.namespaces", "finance, ops"));
    }

    @Test void declaredConnectionsAreOfferedWithoutTheirCredentials() {
        configure();
        assertThat(plugin.schema().toString()).contains("enum=[prod]").doesNotContain("password");
    }

    @Test void validatesConnectionAndInterval() {
        configure();
        plugin.validate(Map.of("connection", "prod", "job", "Nightly"));
        plugin.validate(Map.of("connection", "${inputs.server}", "job", "Nightly"));
        assertThatThrownBy(() -> plugin.validate(Map.of("connection", "test", "job", "Nightly"))).hasMessageContaining("Unknown SQL Server connection");
        assertThatThrownBy(() -> plugin.validate(Map.of("connection", "prod", "job", "Nightly", "pollSeconds", 0))).hasMessageContaining("pollSeconds");
    }

    @Test void rejectsInvalidSettings() {
        assertThatThrownBy(() -> plugin.configure(Map.of("connection.prod.url", "jdbc:h2:mem:x"))).hasMessageContaining("jdbc:sqlserver://");
        assertThatThrownBy(() -> plugin.configure(Map.of("conection.prod.url", "x"))).hasMessageContaining("Unknown setting");
    }

    @Test void readsAgentDurationsAndStatuses() {
        assertThat(SqlServerAgentPlugin.seconds(13005)).isEqualTo(5405);
        assertThat(SqlServerAgentPlugin.status(1)).isEqualTo("succeeded");
        assertThat(SqlServerAgentPlugin.status(3)).isEqualTo("cancelled");
    }
}
