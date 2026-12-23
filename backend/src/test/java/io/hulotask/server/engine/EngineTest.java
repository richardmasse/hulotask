package io.hulotask.server.engine;

import static io.hulotask.server.TestSupport.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import io.hulotask.server.execution.Execution;
import io.hulotask.server.execution.ExecutionStatus;
import io.hulotask.server.execution.TaskStatus;
import io.hulotask.server.workflow.DefinitionException;
import io.hulotask.server.workflow.Workflow;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:test;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "hulotask.workers=4"})
@AutoConfigureMockMvc
class EngineTest {
    @Autowired Engine engine;
    @Autowired MockMvc mvc;

    private String workflow(String tasks) { return "id: test-" + UUID.randomUUID() + "\ntasks:\n" + tasks; }
    private Execution run(String source) { Workflow flow = engine.save(source); return finished(engine, engine.start(flow.id, Map.of(), "TEST")); }

    @Test void validatesCyclesAndUnknownFields() {
        assertThatThrownBy(() -> engine.definitions.parse(workflow("  - id: a\n    type: shell\n    command: echo hi\n    dependsOn: [b]\n  - id: b\n    type: shell\n    command: echo hi\n    dependsOn: [a]\n")))
                .hasMessageContaining("cycle").isInstanceOf(DefinitionException.class);
        assertThatThrownBy(() -> engine.definitions.parse(workflow("  - id: a\n    type: shell\n    command: echo hi\n    typo: true\n"))).hasMessageContaining("Invalid YAML");
        assertThatThrownBy(() -> engine.definitions.parse(workflow("  - id: a\n    type: shell\n    command: echo hi\n    dependsOn: [{task: a, when: sometimes}]\n")))
                .hasMessageContaining("success, failure or always");
    }

    @Test void validationErrorsNameTheTask() throws Exception {
        String yaml = workflow("  - id: good\n    type: shell\n    command: echo hi\n  - id: broken\n    type: http\n    url: not-a-url\n");
        mvc.perform(post("/api/workflows/validate").header("X-API-Key", "local-development-key").contentType("application/json")
                        .content("{\"yaml\":" + new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(yaml) + "}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.taskId").value("broken"));
    }

    @Test void executesGraphAndPersistsLogs() {
        Execution run = run(workflow("  - id: a\n    type: shell\n    command: echo hello\n  - id: b\n    type: shell\n    command: echo downstream\n    dependsOn: [a]\n"));
        assertThat(run.status).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(tasks(engine, run)).hasSize(2);
        assertThat(task(engine, run, "a").logs()).contains("hello");
        assertThat(task(engine, run, "b").logs()).contains("downstream");
    }

    @Test void independentBranchesDoNotWaitForEachOther() {
        String slow = WINDOWS ? "ping -n 4 127.0.0.1" : "sleep 3";
        Execution run = run(workflow("  - id: slow\n    type: shell\n    command: '" + slow + "'\n  - id: fast\n    type: shell\n    command: echo fast\n"
                + "  - id: after-fast\n    type: shell\n    command: echo next\n    dependsOn: [fast]\n"));
        assertThat(run.status).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(task(engine, run, "after-fast").finishedAt()).isBefore(task(engine, run, "slow").finishedAt());
    }

    private static final String SLOW = WINDOWS ? "ping -n 4 127.0.0.1" : "sleep 3";
    private static String shell(String id, String command, String extra) {
        return "  - id: " + id + "\n    type: shell\n    command: '" + command + "'\n" + extra;
    }
    private static String join(String mode, String first, String second) {
        return "    startWhen: " + mode + "\n    dependsOn: [{task: " + first + "}, {task: " + second + "}]\n";
    }

    @Test void startsOnlyWhenBothPredecessorsSucceed() {
        Execution ok = run(workflow(shell("a", "echo a", "") + shell("b", "echo b", "") + shell("next", "echo next", join("all", "a", "b"))));
        assertThat(ok.status).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(task(engine, ok, "next").status()).isEqualTo(TaskStatus.SUCCESS);
        Execution ko = run(workflow(shell("a", "echo a", "") + shell("b", "exit 1", "") + shell("next", "echo next", join("all", "a", "b"))));
        assertThat(task(engine, ko, "next").status()).isEqualTo(TaskStatus.SKIPPED);
    }

    @Test void startsOnceAsSoonAsOnePredecessorSucceeds() {
        Execution run = run(workflow(shell("slow", SLOW, "") + shell("fast", "echo fast", "") + shell("next", "echo next", join("any", "slow", "fast"))));
        assertThat(run.status).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(task(engine, run, "next").finishedAt()).isBefore(task(engine, run, "slow").finishedAt());
        assertThat(task(engine, run, "next").attempt()).isEqualTo(1);
        assertThat(task(engine, run, "next").logs().split("next", -1)).hasSize(2);
    }

    @Test void firstSuccessWaitsForTheOtherWhenOneFails() {
        Execution run = run(workflow(shell("ko", "exit 1", "") + shell("slow", SLOW, "") + shell("next", "echo next", join("any", "ko", "slow"))));
        assertThat(task(engine, run, "next").status()).isEqualTo(TaskStatus.SUCCESS);
        assertThat(task(engine, run, "next").startedAt()).isAfterOrEqualTo(task(engine, run, "slow").finishedAt());
        assertThat(run.status).isEqualTo(ExecutionStatus.FAILED); // nobody handles the failure of "ko"
        Execution none = run(workflow(shell("a", "exit 1", "") + shell("b", "exit 1", "") + shell("next", "echo next", join("any", "a", "b"))));
        assertThat(task(engine, none, "next").status()).isEqualTo(TaskStatus.SKIPPED);
    }

    @Test void startsAsSoonAsOnePredecessorEndsWhateverItsResult() {
        Execution run = run(workflow(shell("ko", "exit 1", "") + shell("slow", SLOW, "")
                + shell("next", "echo next", "    startWhen: any\n    dependsOn: [{task: ko, when: always}, {task: slow, when: always}]\n")));
        assertThat(run.status).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(task(engine, run, "next").finishedAt()).isBefore(task(engine, run, "slow").finishedAt());
    }

    @Test void aSkippedBranchDoesNotCountAsTheFirstToEnd() {
        String branches = shell("root", "echo root", "") + shell("on-error", "echo error", "    dependsOn: [{task: root, when: failure}]\n")
                + shell("on-success", SLOW, "    dependsOn: [root]\n");
        Execution run = run(workflow(branches + shell("next", "echo next", "    startWhen: any\n    dependsOn: [{task: on-error, when: always}, {task: on-success, when: always}]\n")));
        assertThat(task(engine, run, "on-error").status()).isEqualTo(TaskStatus.SKIPPED);
        assertThat(task(engine, run, "next").startedAt()).isAfterOrEqualTo(task(engine, run, "on-success").finishedAt());
    }

    @Test void validatesTheStartCondition() {
        assertThatThrownBy(() -> engine.definitions.parse(workflow(shell("a", "echo a", "") + shell("b", "echo b", "    startWhen: first\n    dependsOn: [a]\n"))))
                .hasMessageContaining("startWhen").isInstanceOf(DefinitionException.class);
    }

    @Test void retriesFailureAndSkipsDownstream() {
        Execution run = run(workflow("  - id: fail\n    type: shell\n    command: exit 7\n    retries: 2\n    retryDelaySeconds: 0\n  - id: blocked\n    type: shell\n    command: echo wrong\n    dependsOn: [fail]\n"));
        assertThat(run.status).isEqualTo(ExecutionStatus.FAILED);
        assertThat(run.error).contains("fail");
        assertThat(task(engine, run, "fail").attempt()).isEqualTo(3);
        assertThat(task(engine, run, "fail").exitCode()).isEqualTo(7);
        assertThat(task(engine, run, "blocked").status()).isEqualTo(TaskStatus.SKIPPED);
    }

    @Test void failureBranchHandlesTheFailure() {
        Execution run = run(workflow("  - id: load\n    type: shell\n    command: exit 2\n"
                + "  - id: notify\n    type: shell\n    command: echo notified\n    dependsOn: [{task: load, when: failure}]\n"
                + "  - id: publish\n    type: shell\n    command: echo wrong\n    dependsOn: [load]\n"
                + "  - id: cleanup\n    type: shell\n    command: echo cleaned\n    dependsOn: [{task: load, when: always}]\n"));
        assertThat(run.status).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(task(engine, run, "notify").status()).isEqualTo(TaskStatus.SUCCESS);
        assertThat(task(engine, run, "cleanup").status()).isEqualTo(TaskStatus.SUCCESS);
        assertThat(task(engine, run, "publish").status()).isEqualTo(TaskStatus.SKIPPED);
    }

    @Test void failureBranchIsSkippedOnSuccess() {
        Execution run = run(workflow("  - id: load\n    type: shell\n    command: echo ok\n"
                + "  - id: notify\n    type: shell\n    command: echo wrong\n    dependsOn: [{task: load, when: failure}]\n"));
        assertThat(run.status).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(task(engine, run, "notify").status()).isEqualTo(TaskStatus.SKIPPED);
    }

    @Test void replayUsesSnapshotRatherThanUpdatedDefinition() {
        Workflow flow = engine.save(workflow("  - id: a\n    type: shell\n    command: echo original\n"));
        Execution original = finished(engine, engine.start(flow.id, Map.of(), "TEST"));
        engine.save(flow.yaml.replace("echo original", "exit 1"));
        Execution replay = finished(engine, engine.replay(original.id));
        assertThat(replay.status).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(tasks(engine, replay).getFirst().output()).contains("original");
    }

    @Test void conditionalBranchAndContinueOnFailure() {
        Execution run = run(workflow("  - id: a\n    type: shell\n    command: exit 3\n    continueOnFailure: true\n  - id: b\n    type: shell\n    command: echo recovered\n    dependsOn: [a]\n"
                + "  - id: conditional\n    type: shell\n    command: echo wrong\n    condition: inputs.environment == production\n"));
        assertThat(run.status).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(task(engine, run, "b").status()).isEqualTo(TaskStatus.SUCCESS);
        assertThat(task(engine, run, "conditional").status()).isEqualTo(TaskStatus.SKIPPED);
    }

    @Test void expressionsInCommandsAndConditions() {
        String yaml = "id: expr-" + UUID.randomUUID() + "\ninputs:\n  annee: \"2000\"\n  env: dev\ntasks:\n"
                + "  - id: computed\n    type: shell\n    command: \"echo next=${inputs.annee + 1} day=${format(today(), 'yyyy')}\"\n"
                + "  - id: prod-only\n    type: shell\n    command: echo prod\n    condition: \"inputs.env == 'prod' && inputs.annee >= 2026\"\n"
                + "  - id: not-test\n    type: shell\n    command: echo test\n    condition: \"inputs.env != 'prod'\"\n"
                + "  - id: former\n    type: shell\n    command: echo former\n    condition: inputs.env == prod\n";
        Workflow flow = engine.save(yaml);
        Execution run = finished(engine, engine.start(flow.id, Map.of("annee", "2026", "env", "prod"), "TEST"));
        assertThat(run.status).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(task(engine, run, "computed").logs()).contains("next=2027 day=" + java.time.LocalDate.now().getYear());
        assertThat(task(engine, run, "prod-only").status()).isEqualTo(TaskStatus.SUCCESS);
        assertThat(task(engine, run, "not-test").status()).isEqualTo(TaskStatus.SKIPPED);
        assertThat(task(engine, run, "former").status()).isEqualTo(TaskStatus.SUCCESS);
    }

    @Test void conditionThatCannotBeEvaluatedFailsTheTask() {
        Workflow flow = engine.save(workflow("  - id: odd\n    type: shell\n    command: echo never\n    condition: \"inputs.n / 0 == 1\"\n"));
        Execution run = finished(engine, engine.start(flow.id, Map.of("n", "4"), "TEST"));
        assertThat(run.status).isEqualTo(ExecutionStatus.FAILED);
        assertThat(task(engine, run, "odd").status()).isEqualTo(TaskStatus.FAILED);
        assertThat(run.error).contains("Condition « inputs.n / 0 == 1 »").contains("division par zéro");
    }

    @Test void invalidExpressionsAreRefusedOnSave() {
        assertThatThrownBy(() -> engine.definitions.parse(workflow("  - id: typo\n    type: shell\n    command: \"echo ${formt(today(), 'yyyy')}\"\n")))
                .isInstanceOf(DefinitionException.class).hasMessageContaining("fonction inconnue");
        assertThatThrownBy(() -> engine.definitions.parse(workflow("  - id: cond\n    type: shell\n    command: echo hi\n    condition: \"inputs.env == 'prod' &&\"\n")))
                .isInstanceOf(DefinitionException.class).hasMessageContaining("syntaxe");
        assertThatCode(() -> engine.definitions.parse(workflow("  - id: shell-vars\n    type: shell\n    command: \"echo ${HOME} ${item}\"\n")))
                .doesNotThrowAnyException();
    }

    @Test void workflowConcurrencyLimitIsRespected() {
        String sleep = WINDOWS ? "ping -n 3 127.0.0.1" : "sleep 2";
        Workflow flow = engine.save("id: limited-" + UUID.randomUUID() + "\nconcurrency: 1\ntasks:\n  - id: wait\n    type: shell\n    command: '" + sleep + "'\n");
        Execution first = engine.start(flow.id, Map.of(), "TEST"), second = engine.start(flow.id, Map.of(), "TEST");
        first = finished(engine, first);
        second = finished(engine, second);
        assertThat(second.startedAt).isAfterOrEqualTo(first.finishedAt);
    }

    @Test void apiRequiresKey() throws Exception {
        mvc.perform(get("/api/workflows")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/workflows").header("X-API-Key", "local-development-key")).andExpect(status().isOk());
        mvc.perform(post("/api/agent/v1/poll").contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
    }

    @Test void taskTypesDescribeSchemas() throws Exception {
        mvc.perform(get("/api/task-types").header("X-API-Key", "local-development-key")).andExpect(status().isOk())
                .andExpect(jsonPath("$.types[?(@.type=='shell')].schema.required[0]").value("command"))
                .andExpect(jsonPath("$.common.properties.retries.maximum").value(10));
    }
}
