package io.hulotask.server.workflow;

import static org.assertj.core.api.Assertions.*;

import io.hulotask.protocol.Slugs;
import io.hulotask.server.TestSupport;
import io.hulotask.server.engine.Engine;
import io.hulotask.server.execution.Execution;
import io.hulotask.server.execution.ExecutionStatus;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:names;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000")
@org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
class NamesTest {
    @Autowired org.springframework.test.web.servlet.MockMvc mvc;
    @Autowired Engine engine;

    @Test void derivesIdsFromNames() {
        assertThat(Slugs.of("  Clôture du mois (n° 2) ! ")).isEqualTo("cloture-du-mois-n-2");
        assertThat(Slugs.of("Œuvre_A/B")).isEqualTo("oeuvre-a-b");
        assertThat(Slugs.of("???")).isEmpty();
        assertThat(Slugs.of("a".repeat(69) + " bcd")).isEqualTo("a".repeat(69));
    }

    @Test void workflowIdComesFromItsNameAndSurvivesARename() {
        String tasks = "tasks:\n  - name: Première étape\n    description: Dit bonjour\n    type: shell\n    command: echo hi\n  - name: Suite\n    type: shell\n    command: echo ok\n    dependsOn: [premiere-etape]\n";
        Workflow saved = engine.save("# month end\nname: Clôture du mois\ndescription: Fin de mois\n" + tasks);
        assertThat(saved.id).isEqualTo("cloture-du-mois");
        assertThat(saved.name).isEqualTo("Clôture du mois");
        assertThat(saved.description).isEqualTo("Fin de mois");
        assertThat(saved.yaml).startsWith("id: \"cloture-du-mois\"\n# month end\nname:");
        Execution run = TestSupport.finished(engine, engine.start(saved.id, Map.of(), "TEST"));
        assertThat(run.status).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(engine.definitions.compile(run.definition, run.definitionHash).task("premiere-etape").orElseThrow().name()).isEqualTo("Première étape");
        Workflow renamed = engine.save(saved.yaml.replace("name: Clôture du mois", "name: Clôture mensuelle"));
        assertThat(renamed.id).isEqualTo(saved.id);
        assertThat(renamed.name).isEqualTo("Clôture mensuelle");
    }

    @Test void writesTheIdInAnyYamlStyle() {
        assertThat(engine.definitions.parse(engine.definitions.withId("{name: 2024, tasks: [{name: a, type: shell, command: echo}]}", "2024")).id()).isEqualTo("2024");
        assertThat(engine.definitions.withId("---\nname: A\n", "a")).contains("id: \"a\"").contains("name: \"A\"");
        assertThat(engine.definitions.withId("id: kept\nname: A\n", "a")).isEqualTo("id: kept\nname: A\n");
    }

    @Test void scheduleIdComesFromItsName() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/schedules").header("X-API-Key", "local-development-key")
                        .contentType("application/json").content("{\"name\": \"Chaque matin (été)\", \"kind\": \"CRON\", \"cron\": \"0 9 * * *\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.id").value("chaque-matin-ete"));
    }

    @Test void rejectsUnusableNames() {
        assertThatThrownBy(() -> engine.definitions.parse("name: '???'\ntasks: [{name: a, type: shell, command: echo}]")).hasMessageContaining("needs a name");
        assertThatThrownBy(() -> engine.definitions.parse("name: A\ntasks: [{type: shell, command: echo}]")).hasMessageContaining("Every task needs a name");
        assertThatThrownBy(() -> engine.definitions.parse("name: A\ntasks: [{name: B c, type: shell, command: echo}, {name: b-C, type: shell, command: echo}]")).hasMessageContaining("unique");
    }
}
