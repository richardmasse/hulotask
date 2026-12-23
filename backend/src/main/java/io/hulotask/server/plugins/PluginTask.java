package io.hulotask.server.plugins;

import io.hulotask.plugin.*;
import io.hulotask.protocol.AgentProtocol.Assignment;
import io.hulotask.protocol.Slugs;
import io.hulotask.server.namespace.Namespaces;
import io.hulotask.server.security.Secrets;
import io.hulotask.server.task.TaskPlugin;
import io.hulotask.server.workflow.DefinitionException;
import io.hulotask.server.workflow.Flow;
import java.util.Map;
import java.util.concurrent.*;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Runs an installed plugin as a task type of the built-in agent: class loader, timeout and errors are handled here. */
final class PluginTask implements TaskPlugin {
    private static final Logger log = LoggerFactory.getLogger(PluginTask.class);
    private static final int MAX_OUTPUT = 90000;
    private static final ScheduledExecutorService TIMERS =
            Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("hulotask-plugin-timeouts").factory());

    private final HulotaskPlugin plugin;
    private final PluginJar jar;
    private final Secrets secrets;
    private final String type, label, description;

    PluginTask(HulotaskPlugin plugin, PluginJar jar, Secrets secrets) {
        this.plugin = plugin;
        this.secrets = secrets;
        this.jar = jar;
        this.type = plugin.type() == null ? Slugs.of(plugin.label()) : plugin.type();
        this.label = plugin.label() == null || plugin.label().isBlank() ? type : plugin.label();
        this.description = plugin.description() == null ? "" : plugin.description();
    }

    @Override public String type() { return type; }
    @Override public String label() { return label; }
    @Override public String description() { return description; }
    @Override public boolean installed() { return true; }

    @Override public Map<String, Object> schema() {
        try {
            Map<String, Object> schema = jar.inLoader(plugin::schema);
            if (schema != null) return schema;
        } catch (Exception e) {
            log.warn("Plugin {} could not describe its parameters", type, e);
        }
        return Map.of("type", "object", "properties", Map.of());
    }

    @Override public void validate(Flow.Task task) {
        try {
            jar.inLoader(() -> { plugin.validate(task.params() == null ? Map.of() : task.params()); return null; });
        } catch (Exception e) {
            throw new DefinitionException(task.id(), e instanceof IllegalArgumentException ? e.getMessage() : "Plugin " + type + ": " + e);
        }
    }

    @Override public Result execute(Flow.Task task, Map<String, String> inputs, Consumer<String> out) {
        throw new UnsupportedOperationException("Installed plugins run from an assignment");
    }

    @Override public Result execute(Assignment assignment, Flow.Task task, Consumer<String> out) throws Exception {
        if (!jar.acquire()) throw new IllegalStateException("Plugin " + type + " was removed or reloaded; run the task again");
        Deadline deadline = new Deadline(Thread.currentThread());
        ScheduledFuture<?> timer = TIMERS.schedule(deadline, Math.max(1, assignment.timeoutSeconds()), TimeUnit.SECONDS);
        try {
            Map<String, Object> params = secrets.open(assignment.params(), task == null ? null : task.params(), schema(), type);
            PluginResult result = jar.inLoader(() -> plugin.execute(new Context(assignment, params, out)));
            if (result == null) return new Result(0, "");
            String output = result.output() == null ? "" : result.output();
            return new Result(result.exitCode(), output.length() > MAX_OUTPUT ? output.substring(0, MAX_OUTPUT) : output);
        } catch (Exception e) {
            if (deadline.expired) throw new TimeoutException("Task exceeded " + assignment.timeoutSeconds() + " seconds");
            throw e;
        } finally {
            deadline.finish();
            timer.cancel(false);
            jar.release();
        }
    }

    /** Interrupts the task's thread, but never after the task has finished. */
    private static final class Deadline implements Runnable {
        private final Thread thread;
        private boolean finished;
        volatile boolean expired;
        Deadline(Thread thread) { this.thread = thread; }
        @Override public synchronized void run() { if (!finished) { expired = true; thread.interrupt(); } }
        synchronized void finish() { finished = true; }
    }

    private record Context(Assignment assignment, Map<String, Object> params, Consumer<String> out) implements PluginContext {
        @Override public Map<String, String> inputs() { return assignment.inputs(); }
        @Override public String namespace() { return Namespaces.of(assignment.workflowId()); }
        @Override public String workflowId() { return assignment.workflowId(); }
        @Override public String executionId() { return assignment.executionId(); }
        @Override public String taskId() { return assignment.taskId(); }
        @Override public int attempt() { return assignment.attempt(); }
        @Override public int timeoutSeconds() { return assignment.timeoutSeconds(); }
        @Override public void log(String line) { out.accept(line + "\n"); }
    }
}
