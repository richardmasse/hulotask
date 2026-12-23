package io.hulotask.server.engine;

import io.hulotask.server.execution.ExecutionRepository;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

/**
 * Starts queued executions within the global and per-workflow concurrency limits. Woken up
 * immediately when an execution is queued or finishes; otherwise checks every 500 ms. Uses one
 * projection query and one aggregate query per pass, whatever the queue size.
 */
@Component
public class Dispatcher implements SmartLifecycle {
    private static final Logger log = LoggerFactory.getLogger(Dispatcher.class);
    private final ExecutionRepository executions;
    private final Coordinator coordinator;
    private final Signals signals;
    private final int maxActive;
    private volatile boolean running;
    private Thread thread;

    public Dispatcher(ExecutionRepository executions, Coordinator coordinator, Signals signals,
                      @Value("${hulotask.max-active-executions:200}") int maxActive) {
        if (maxActive < 1) throw new IllegalArgumentException("hulotask.max-active-executions must be positive");
        this.executions = executions; this.coordinator = coordinator; this.signals = signals; this.maxActive = maxActive;
    }

    public void dispatchOnce() {
        var queued = executions.findQueued(PageRequest.of(0, 200));
        if (queued.isEmpty()) return;
        Map<String, Long> running = new HashMap<>();
        long total = 0;
        for (Object[] row : executions.countRunningRootsByWorkflow()) {
            running.put((String) row[0], (Long) row[1]);
            total += (Long) row[1];
        }
        for (var run : queued) {
            if (run.parentExecutionId() != null) { coordinator.start(run.id()); continue; }
            if (total >= maxActive) continue;
            long current = running.getOrDefault(run.workflowId(), 0L);
            if (run.concurrencyLimit() != null && current >= run.concurrencyLimit()) continue;
            coordinator.start(run.id());
            running.put(run.workflowId(), current + 1);
            total++;
        }
    }

    private void loop() {
        while (running) {
            try {
                dispatchOnce();
                signals.await(Coordinator.DISPATCH, 500);
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                log.warn("Dispatch pass failed", e);
                try { Thread.sleep(1000); } catch (InterruptedException interrupted) { return; }
            }
        }
    }

    @Override public void start() {
        running = true;
        thread = Thread.ofVirtual().name("hulotask-dispatcher").start(this::loop);
    }
    @Override public void stop() {
        running = false;
        if (thread != null) thread.interrupt();
    }
    @Override public boolean isRunning() { return running; }
}
