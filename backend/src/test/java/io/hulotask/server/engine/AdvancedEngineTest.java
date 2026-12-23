package io.hulotask.server.engine;

import static io.hulotask.server.TestSupport.*;
import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;

import io.hulotask.server.execution.Execution;
import io.hulotask.server.execution.ExecutionStatus;
import io.hulotask.server.execution.TaskStatus;
import io.hulotask.server.workflow.Workflow;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:advanced;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "hulotask.workers=4"})
class AdvancedEngineTest {
    @Autowired Engine engine;

    private String id() { return "advanced-" + UUID.randomUUID(); }

    @Test void loopExposesItemsAndCapturesOutput() {
        String command = WINDOWS ? "echo %HULOTASK_INPUT_ITEM%" : "echo $HULOTASK_INPUT_ITEM";
        Workflow flow = engine.save("id: " + id() + "\ntasks:\n  - id: loop\n    type: shell\n    command: '" + command + "'\n    forEach: [one, two, three]\n");
        Execution run = finished(engine, engine.start(flow.id, Map.of(), "TEST"));
        assertThat(run.status).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(tasks(engine, run).getFirst().output()).contains("one", "two", "three");
    }

    @Test void subflowPersistsParentLink() {
        Workflow child = engine.save("id: " + id() + "\ntasks:\n  - id: hello\n    type: shell\n    command: echo child\n");
        Workflow parent = engine.save("id: " + id() + "\ntasks:\n  - id: call\n    type: subflow\n    workflow: " + child.id + "\n");
        Execution run = finished(engine, engine.start(parent.id, Map.of(), "TEST"));
        assertThat(run.status).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(engine.executions.findByParentExecutionId(run.id)).hasSize(1).allMatch(e -> e.status == ExecutionStatus.SUCCESS);
        assertThat(task(engine, run, "call").childExecutionId()).isNotNull();
    }

    @Test void failingSubflowFailsParentTask() {
        Workflow child = engine.save("id: " + id() + "\ntasks:\n  - id: boom\n    type: shell\n    command: exit 4\n");
        Workflow parent = engine.save("id: " + id() + "\ntasks:\n  - id: call\n    type: subflow\n    workflow: " + child.id + "\n");
        Execution run = finished(engine, engine.start(parent.id, Map.of(), "TEST"));
        assertThat(run.status).isEqualTo(ExecutionStatus.FAILED);
        assertThat(task(engine, run, "call").status()).isEqualTo(TaskStatus.FAILED);
    }

    @Test void backfillIsBoundedAndDeduplicated() {
        Workflow flow = engine.save("id: " + id() + "\ncron: '0 0 0 * * *'\ntasks:\n  - id: hello\n    type: shell\n    command: echo backfill\n");
        Instant from = Instant.parse("2026-01-01T00:00:00Z"), to = Instant.parse("2026-01-03T00:00:00Z");
        assertThat(engine.backfill(flow.id, from, to)).hasSize(3);
        assertThat(engine.backfill(flow.id, from, to)).isEmpty();
        assertThatThrownBy(() -> engine.backfill(flow.id, from, from.plus(200, java.time.temporal.ChronoUnit.DAYS))).hasMessageContaining("100 occurrences");
    }

    @Test void cancellationStopsLongTask() {
        Workflow flow = engine.save("id: " + id() + "\ntasks:\n  - id: wait\n    type: shell\n    command: '" + SLEEP_15 + "'\n  - id: next\n    type: shell\n    command: echo never\n    dependsOn: [wait]\n");
        Execution run = engine.start(flow.id, Map.of(), "TEST");
        await().atMost(Duration.ofSeconds(10)).until(() -> task(engine, run, "wait").status() == TaskStatus.RUNNING);
        engine.cancel(run.id);
        assertThat(engine.get(run.id).status).isEqualTo(ExecutionStatus.CANCELLED);
        await().atMost(Duration.ofSeconds(10)).until(() -> tasks(engine, run).stream().allMatch(t -> t.status() == TaskStatus.CANCELLED));
    }

    @Test void cancellingParentCancelsSubflow() {
        Workflow child = engine.save("id: " + id() + "\ntasks:\n  - id: wait\n    type: shell\n    command: '" + SLEEP_15 + "'\n");
        Workflow parent = engine.save("id: " + id() + "\ntasks:\n  - id: call\n    type: subflow\n    workflow: " + child.id + "\n");
        Execution run = engine.start(parent.id, Map.of(), "TEST");
        await().atMost(Duration.ofSeconds(10)).until(() -> engine.executions.findByParentExecutionId(run.id).stream().anyMatch(e -> e.status == ExecutionStatus.RUNNING));
        engine.cancel(run.id);
        await().atMost(Duration.ofSeconds(10)).until(() -> engine.executions.findByParentExecutionId(run.id).stream().allMatch(e -> e.status == ExecutionStatus.CANCELLED));
    }

    @Test void taskTimeoutFailsAndRecordsReason() {
        Workflow flow = engine.save("id: " + id() + "\ntasks:\n  - id: wait\n    type: shell\n    command: '" + SLEEP_15 + "'\n    timeoutSeconds: 1\n");
        Execution run = finished(engine, engine.start(flow.id, Map.of(), "TEST"));
        assertThat(run.status).isEqualTo(ExecutionStatus.FAILED);
        assertThat(tasks(engine, run).getFirst().logs()).contains("exceeded");
    }

    @Test void manyExecutionsRunInParallel() {
        Workflow flow = engine.save("id: " + id() + "\ntasks:\n  - id: a\n    type: shell\n    command: echo a\n  - id: b\n    type: shell\n    command: echo b\n    dependsOn: [a]\n");
        List<Execution> runs = new ArrayList<>();
        for (int i = 0; i < 20; i++) runs.add(engine.start(flow.id, Map.of(), "TEST"));
        for (Execution run : runs) assertThat(finished(engine, run).status).isEqualTo(ExecutionStatus.SUCCESS);
    }
}
