package io.hulotask.server.engine;

import io.hulotask.protocol.AgentProtocol.Outcome;
import io.hulotask.server.agent.AgentInstance;
import io.hulotask.server.agent.AgentInstanceRepository;
import io.hulotask.server.task.TaskPlugin;
import io.hulotask.server.workflow.Definitions;
import java.net.InetAddress;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Executes shell, HTTP and installed plugin tasks of the {@code default} worker group inside the server process. It uses
 * exactly the same queue, leases and heartbeats as remote agents; it only skips the HTTP hop.
 * Disable it ({@code hulotask.builtin-agent.enabled=false}) to keep the control plane free of
 * user commands.
 */
@Component
public class BuiltinAgent implements SmartLifecycle {
    private static final Logger log = LoggerFactory.getLogger(BuiltinAgent.class);
    static final int LEASE_SECONDS = 30;
    private static final int MAX_LOG_PER_ATTEMPT = 1_000_000;

    private final TaskQueue queue;
    private final Coordinator coordinator;
    private final Signals signals;
    private final Definitions definitions;
    private final AgentInstanceRepository agents;
    private final int capacity;
    private final boolean enabled;
    private final String workerId;
    private final Map<String, Running> running = new ConcurrentHashMap<>();
    private ScheduledExecutorService timers;
    private volatile boolean active;
    private Thread loop;

    private static final class Running {
        final TaskQueue.Claim claim;
        final StringBuilder buffer = new StringBuilder();
        volatile Thread thread;
        volatile boolean cancelled;
        int logged;
        Running(TaskQueue.Claim claim) { this.claim = claim; }
    }

    public BuiltinAgent(TaskQueue queue, Coordinator coordinator, Signals signals, Definitions definitions, AgentInstanceRepository agents,
                        @Value("${hulotask.workers}") int capacity,
                        @Value("${hulotask.builtin-agent.enabled:true}") boolean enabled) {
        if (capacity < 1 || capacity > 256) throw new IllegalArgumentException("hulotask.workers must be between 1 and 256");
        this.queue = queue; this.coordinator = coordinator; this.signals = signals; this.definitions = definitions; this.agents = agents;
        this.capacity = capacity; this.enabled = enabled;
        this.workerId = "builtin-" + host() + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    public String workerId() { return workerId; }

    private void run() {
        while (active) {
            try {
                int free = capacity - running.size();
                List<TaskQueue.Claim> claims = free > 0 ? queue.claim(Coordinator.BUILTIN_GROUP, workerId, free, LEASE_SECONDS) : List.of();
                claims.forEach(this::launch);
                if (claims.isEmpty() || claims.size() == free) signals.await(Coordinator.BUILTIN_GROUP, 1000);
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                if (!active) return;
                log.warn("Built-in agent poll failed", e);
                try { Thread.sleep(1000); } catch (InterruptedException interrupted) { return; }
            }
        }
    }

    private void launch(TaskQueue.Claim claim) {
        Running task = new Running(claim);
        running.put(claim.assignment().taskRunId(), task);
        task.thread = Thread.ofVirtual().name("hulotask-task-" + claim.assignment().taskId()).start(() -> execute(task));
    }

    private void execute(Running task) {
        var assignment = task.claim.assignment();
        Outcome outcome;
        Integer exitCode = null;
        String output = "", error = null;
        try {
            TaskPlugin plugin = definitions.plugins().get(assignment.type());
            if (plugin == null) throw new IllegalStateException("No built-in plugin for type " + assignment.type());
            TaskPlugin.Result result = plugin.execute(assignment,
                    Definitions.interpolate(task.claim.task(), assignment.inputs(), assignment.item(), assignment.executionId()),
                    chunk -> append(task, chunk));
            exitCode = result.exitCode();
            output = result.output();
            outcome = result.exitCode() == 0 ? Outcome.SUCCESS : Outcome.FAILED;
        } catch (Exception e) {
            outcome = task.cancelled ? Outcome.CANCELLED : Outcome.FAILED;
            error = task.cancelled ? "Cancelled" : e instanceof TimeoutException ? e.getMessage() : e.toString();
        }
        flush(task);
        Thread.interrupted();
        try {
            coordinator.complete(assignment.taskRunId(), workerId, assignment.attempt(), assignment.iteration(), outcome, exitCode, output, error);
        } catch (RuntimeException e) {
            log.warn("Could not report task {}; its lease will expire and the reaper will settle it", assignment.taskRunId(), e);
        } finally {
            running.remove(assignment.taskRunId());
            queue.release(assignment.taskRunId());
            signals.signal(Coordinator.BUILTIN_GROUP);
        }
    }

    private void append(Running task, String chunk) {
        boolean full;
        synchronized (task) {
            if (task.logged >= MAX_LOG_PER_ATTEMPT) return;
            String accepted = chunk.length() > MAX_LOG_PER_ATTEMPT - task.logged
                    ? chunk.substring(0, MAX_LOG_PER_ATTEMPT - task.logged) + "\n[log truncated]\n" : chunk;
            task.logged += accepted.length();
            task.buffer.append(accepted);
            full = task.buffer.length() >= 16384;
        }
        if (full) flush(task);
    }

    private void flush(Running task) {
        String chunk;
        synchronized (task) {
            if (task.buffer.isEmpty()) return;
            chunk = task.buffer.toString();
            task.buffer.setLength(0);
        }
        try {
            queue.appendLog(task.claim.assignment().taskRunId(), task.claim.assignment().attempt(), chunk);
        } catch (RuntimeException e) {
            log.debug("Log chunk dropped", e);
        }
    }

    private void heartbeat() {
        try {
            if (running.isEmpty()) return;
            for (String id : queue.heartbeat(workerId, new ArrayList<>(running.keySet()), LEASE_SECONDS)) {
                Running task = running.get(id);
                if (task != null && !task.cancelled) {
                    task.cancelled = true;
                    if (task.thread != null) task.thread.interrupt();
                }
            }
        } catch (RuntimeException e) {
            log.debug("Heartbeat failed", e);
        }
    }

    @Override public void start() {
        if (!enabled) return;
        active = true;
        AgentInstance instance = new AgentInstance();
        instance.id = workerId;
        instance.workerGroup = Coordinator.BUILTIN_GROUP;
        instance.appName = "Hulotask (built-in)";
        instance.host = host();
        instance.capacity = capacity;
        instance.registeredAt = instance.lastSeen = Instant.now();
        try { agents.save(instance); } catch (RuntimeException e) { log.warn("Could not register built-in agent", e); }
        timers = Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("hulotask-builtin-timers").factory());
        timers.scheduleWithFixedDelay(this::heartbeat, 1, 1, TimeUnit.SECONDS);
        timers.scheduleWithFixedDelay(() -> running.values().forEach(this::flush), 300, 300, TimeUnit.MILLISECONDS);
        timers.scheduleWithFixedDelay(() -> { try { agents.touch(workerId, Instant.now()); } catch (RuntimeException ignored) { } }, 10, 10, TimeUnit.SECONDS);
        loop = Thread.ofVirtual().name("hulotask-builtin-agent").start(this::run);
        log.info("Built-in agent {} started with {} workers", workerId, capacity);
    }

    @Override public void stop() {
        active = false;
        if (loop != null) loop.interrupt();
        running.values().forEach(task -> { task.cancelled = true; if (task.thread != null) task.thread.interrupt(); });
        if (timers != null) timers.shutdownNow();
    }

    @Override public boolean isRunning() { return active; }

    /** Stops before the dispatcher and the web server, so in-flight reports can still reach the database. */
    @Override public int getPhase() { return Integer.MAX_VALUE - 100; }

    private static String host() {
        try { return InetAddress.getLocalHost().getHostName(); } catch (Exception e) { return "localhost"; }
    }
}
