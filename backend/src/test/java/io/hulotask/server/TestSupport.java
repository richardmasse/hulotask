package io.hulotask.server;

import static org.awaitility.Awaitility.await;

import io.hulotask.server.engine.Engine;
import io.hulotask.server.execution.Execution;
import java.time.Duration;
import java.util.List;
import java.util.Locale;

/** Helpers shared by integration tests. */
public final class TestSupport {
    public static final boolean WINDOWS = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
    public static final String SLEEP_15 = WINDOWS ? "ping -n 15 127.0.0.1" : "sleep 15";

    private TestSupport() {}

    public static Execution finished(Engine engine, Execution run) {
        await().atMost(Duration.ofSeconds(30)).until(() -> !engine.get(run.id).status.active());
        return engine.get(run.id);
    }

    public static List<Engine.TaskView> tasks(Engine engine, Execution run) { return engine.taskViews(run.id); }

    public static Engine.TaskView task(Engine engine, Execution run, String taskId) {
        return tasks(engine, run).stream().filter(t -> t.taskId().equals(taskId)).findFirst().orElseThrow();
    }
}
