package io.hulotask.server.engine;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Defers side effects (events, waking workers, follow-up transitions on other executions) until the
 * current transaction commits. A transaction therefore only ever locks one execution, which rules out
 * deadlocks between parents and subflows.
 */
@Component
public class AfterCommit {
    private static final Logger log = LoggerFactory.getLogger(AfterCommit.class);
    private final ExecutorService async = Executors.newVirtualThreadPerTaskExecutor();

    /** Runs on the committing thread, right after commit (or immediately outside a transaction). */
    public void now(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { safely(action); }
            });
        } else {
            safely(action);
        }
    }

    /** Runs on a virtual thread after commit: for work that opens its own transaction. */
    public void async(Runnable action) { now(() -> async.execute(() -> safely(action))); }

    private void safely(Runnable action) {
        try { action.run(); } catch (RuntimeException e) { log.warn("Deferred action failed; the reaper will retry it", e); }
    }

    @PreDestroy void shutdown() { async.shutdownNow(); }
}
