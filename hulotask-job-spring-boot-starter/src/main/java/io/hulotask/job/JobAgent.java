package io.hulotask.job;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.hulotask.protocol.AgentProtocol.*;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.helpers.MessageFormatter;
import org.springframework.context.SmartLifecycle;

/**
 * Connects the application to Hulotask: publishes the job catalog, long-polls for work, runs
 * jobs on virtual threads (at most {@code max-concurrency} at once), streams their logs, renews
 * leases by heartbeat and reports results. Outbound HTTP only; every call is retried and idempotent.
 */
public class JobAgent implements SmartLifecycle {
    private static final Logger log = LoggerFactory.getLogger(JobAgent.class);
    private static final int MAX_OUTPUT = 90000;
    private static final int MAX_LOG_PER_ATTEMPT = 1_000_000;

    private final HulotaskJobProperties properties;
    private final JobRegistry registry;
    private final OrchestratorClient client;
    private final ObjectMapper mapper;
    private final String group;
    private final String appName;
    private final String instanceId;
    private final Map<String, Running> running = new ConcurrentHashMap<>();
    private final Semaphore slots;
    private final AtomicReference<Instant> lastContact = new AtomicReference<>();
    private final AtomicReference<String> lastError = new AtomicReference<>();
    private volatile boolean active;
    private volatile boolean registered;
    private Thread poller;
    private ScheduledExecutorService timers;

    private final class Running implements JobContext {
        final Assignment assignment;
        final StringBuilder buffer = new StringBuilder();
        volatile Thread thread;
        volatile boolean cancelled;
        volatile boolean timedOut;
        int logged;

        Running(Assignment assignment) { this.assignment = assignment; }

        @Override public String executionId() { return assignment.executionId(); }
        @Override public String workflowId() { return assignment.workflowId(); }
        @Override public String taskId() { return assignment.taskId(); }
        @Override public String taskRunId() { return assignment.taskRunId(); }
        @Override public int attempt() { return assignment.attempt(); }
        @Override public String item() { return assignment.item(); }
        @Override public Map<String, String> inputs() { return assignment.inputs() == null ? Map.of() : assignment.inputs(); }
        @Override public boolean isCancelled() { return cancelled || timedOut; }
        @Override public void progress(int percent) { append("[progress] " + Math.max(0, Math.min(100, percent)) + "%\n"); }
        @Override public void log(String message, Object... args) {
            append(MessageFormatter.arrayFormat(message, args).getMessage() + "\n");
        }

        void append(String text) {
            synchronized (this) {
                if (logged >= MAX_LOG_PER_ATTEMPT) return;
                String accepted = text.length() > MAX_LOG_PER_ATTEMPT - logged ? text.substring(0, MAX_LOG_PER_ATTEMPT - logged) + "\n[log truncated]\n" : text;
                logged += accepted.length();
                buffer.append(accepted);
            }
        }

        void stop(boolean timeout) {
            if (timeout) timedOut = true; else cancelled = true;
            Thread current = thread;
            if (current != null) current.interrupt();
        }
    }

    public JobAgent(HulotaskJobProperties properties, JobRegistry registry, OrchestratorClient client, ObjectMapper mapper, String appName) {
        if (properties.getMaxConcurrency() < 1 || properties.getMaxConcurrency() > 1024)
            throw new IllegalArgumentException("hulotask.agent.max-concurrency must be between 1 and 1024");
        this.properties = properties;
        this.registry = registry;
        this.client = client;
        this.mapper = mapper;
        this.appName = appName == null || appName.isBlank() ? "application" : appName;
        this.group = properties.getWorkerGroup() == null || properties.getWorkerGroup().isBlank() ? this.appName : properties.getWorkerGroup();
        this.instanceId = this.group + "-" + host() + "-" + UUID.randomUUID().toString().substring(0, 8);
        this.slots = new Semaphore(properties.getMaxConcurrency());
    }

    public String instanceId() { return instanceId; }
    public String workerGroup() { return group; }
    public boolean registered() { return registered; }
    public Instant lastContact() { return lastContact.get(); }
    public String lastError() { return lastError.get(); }
    public int runningJobs() { return running.size(); }

    // ------------------------------------------------------------------ life cycle

    @Override public void start() {
        if (active) return;
        active = true;
        timers = Executors.newScheduledThreadPool(2, Thread.ofVirtual().name("hulotask-agent-timer-", 0).factory());
        timers.scheduleWithFixedDelay(() -> running.values().forEach(this::flush), 500, 500, TimeUnit.MILLISECONDS);
        // Cheap when idle (no call without running jobs); renews leases and delivers cancellations within 2 s.
        timers.scheduleWithFixedDelay(this::heartbeat, 2, 2, TimeUnit.SECONDS);
        long refresh = Math.max(30, properties.getCatalogRefresh().toSeconds());
        timers.scheduleWithFixedDelay(() -> { if (registered) register(); }, refresh, refresh, TimeUnit.SECONDS);
        poller = Thread.ofVirtual().name("hulotask-agent-poller").start(this::pollLoop);
        log.info("Hulotask agent {} starting: group '{}', {} job(s): {}", instanceId, group, registry.all().size(),
                registry.all().stream().map(RegisteredJob::name).toList());
    }

    @Override public void stop() {
        if (!active) return;
        active = false;
        if (poller != null) poller.interrupt();
        long deadline = System.currentTimeMillis() + properties.getShutdownTimeout().toMillis();
        while (!running.isEmpty() && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
        running.values().forEach(job -> job.stop(false));
        try { Thread.sleep(200); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        try { client.deregister(new DeregisterRequest(instanceId)); } catch (Exception e) { log.debug("Deregistration failed", e); }
        if (timers != null) timers.shutdownNow();
        registered = false;
    }

    @Override public boolean isRunning() { return active; }

    /** Starts last and stops first, so jobs never run in a half-started or half-stopped context. */
    @Override public int getPhase() { return Integer.MAX_VALUE - 200; }

    // ------------------------------------------------------------------ protocol

    private boolean register() {
        try {
            RegisterResponse response = client.register(new RegisterRequest(instanceId, group, appName, version(), host(),
                    properties.getMaxConcurrency(), registry.all().stream().map(RegisteredJob::descriptor).toList()));
            if (response == null) throw new IllegalStateException("Empty registration response");
            contact();
            if (!registered) log.info("Connected to Hulotask at {} as {}", properties.getUrl(), instanceId);
            registered = true;
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            failure("Registration failed", e);
            return false;
        }
    }

    private void pollLoop() {
        long backoff = 1000;
        while (active) {
            try {
                if (!registered && !register()) { sleep(backoff); backoff = Math.min(backoff * 2, 30000); continue; }
                slots.acquire();
                int free = 1 + slots.drainPermits();
                List<Assignment> assignments;
                try {
                    assignments = client.poll(new PollRequest(instanceId, group, free, (int) properties.getPollWait().toSeconds()));
                } catch (Exception e) {
                    slots.release(free);
                    throw e;
                }
                contact();
                backoff = 1000;
                slots.release(free - assignments.size());
                for (Assignment assignment : assignments) launch(assignment);
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                if (!active) return;
                if (e instanceof OrchestratorClient.RemoteException remote && (remote.status() == 401 || remote.status() == 404)) registered = false;
                failure("Poll failed", e);
                sleep(backoff);
                backoff = Math.min(backoff * 2, 30000);
            }
        }
    }

    private void heartbeat() {
        if (running.isEmpty() || !registered) return;
        try {
            HeartbeatResponse response = client.heartbeat(new HeartbeatRequest(instanceId, new ArrayList<>(running.keySet())));
            contact();
            if (response != null && response.cancel() != null) {
                for (String id : response.cancel()) {
                    Running job = running.get(id);
                    if (job != null && !job.cancelled) {
                        job.log("Cancellation requested by the orchestrator");
                        job.stop(false);
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            failure("Heartbeat failed", e);
        }
    }

    // ------------------------------------------------------------------ execution

    private void launch(Assignment assignment) {
        Running job = new Running(assignment);
        running.put(assignment.taskRunId(), job);
        job.thread = Thread.ofVirtual().name("hulotask-job-" + assignment.job()).start(() -> execute(job));
    }

    private void execute(Running job) {
        Assignment assignment = job.assignment;
        ScheduledFuture<?> timeout = timers.schedule(() -> job.stop(true), Math.max(1, assignment.timeoutSeconds()), TimeUnit.SECONDS);
        Outcome outcome;
        String output = "", error = null;
        try {
            RegisteredJob registered = registry.find(assignment.job())
                    .orElseThrow(() -> new IllegalStateException("Job " + assignment.job() + " is not published by instance " + instanceId));
            Object result = registered.invoke(assignment.params(), job);
            output = toOutput(result);
            outcome = Outcome.SUCCESS;
        } catch (Throwable e) {
            if (job.timedOut) {
                outcome = Outcome.FAILED;
                error = "Job exceeded " + assignment.timeoutSeconds() + " seconds";
            } else if (job.cancelled || e instanceof JobCancelledException) {
                outcome = Outcome.CANCELLED;
                error = "Cancelled";
            } else {
                outcome = Outcome.FAILED;
                error = e.toString();
                job.append(stackTrace(e));
            }
            if (e instanceof Error fatal && !(e instanceof AssertionError)) log.error("Job {} raised a fatal error", assignment.job(), fatal);
        } finally {
            timeout.cancel(false);
            Thread.interrupted();
        }
        flush(job);
        report(assignment, new CompleteRequest(instanceId, assignment.attempt(), assignment.iteration(), outcome, outcome == Outcome.SUCCESS ? 0 : 1,
                output.length() > MAX_OUTPUT ? output.substring(0, MAX_OUTPUT) : output, error));
        running.remove(assignment.taskRunId());
        slots.release();
    }

    private void report(Assignment assignment, CompleteRequest request) {
        long delay = 500;
        for (int attempt = 1; attempt <= 8; attempt++) {
            try {
                client.complete(assignment.taskRunId(), request);
                contact();
                return;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                failure("Could not report job result (attempt " + attempt + ")", e);
                sleep(delay);
                delay = Math.min(delay * 2, 10000);
            }
        }
        log.error("Result of task {} could not be reported; the orchestrator will retry it when its lease expires", assignment.taskRunId());
    }

    private void flush(Running job) {
        String chunk;
        synchronized (job) {
            if (job.buffer.isEmpty()) return;
            chunk = job.buffer.toString();
            job.buffer.setLength(0);
        }
        try {
            client.log(job.assignment.taskRunId(), new LogRequest(instanceId, job.assignment.attempt(), job.assignment.iteration(), chunk));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.debug("Log chunk dropped", e);
        }
    }

    private String toOutput(Object result) throws Exception {
        if (result == null) return "";
        if (result instanceof CharSequence text) return text.toString();
        return mapper.writerWithDefaultPrettyPrinter().writeValueAsString(result);
    }

    // ------------------------------------------------------------------ helpers

    private void contact() {
        lastContact.set(Instant.now());
        lastError.set(null);
    }

    private void failure(String message, Exception e) {
        lastError.set(message + ": " + e.getMessage());
        log.warn("{}: {}", message, e.toString());
    }

    private static void sleep(long millis) {
        try { Thread.sleep(millis); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private static String stackTrace(Throwable e) {
        StringWriter text = new StringWriter();
        e.printStackTrace(new PrintWriter(text));
        String trace = text.toString();
        return trace.length() > 8000 ? trace.substring(0, 8000) + "\n…\n" : trace;
    }

    private String version() {
        Package pkg = registry.all().stream().findFirst().map(j -> j.method().getDeclaringClass().getPackage()).orElse(null);
        return pkg == null ? null : pkg.getImplementationVersion();
    }

    private static String host() {
        try { return InetAddress.getLocalHost().getHostName(); } catch (Exception e) { return "localhost"; }
    }
}
