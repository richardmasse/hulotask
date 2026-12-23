package io.hulotask.server.engine;

import java.util.function.Supplier;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Runs a unit of work in a new transaction and retries it on lock or optimistic-version conflicts. */
@Component
public class Tx {
    private static final int ATTEMPTS = 8;
    private final TransactionTemplate template;

    public Tx(PlatformTransactionManager manager) {
        template = new TransactionTemplate(manager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public <T> T call(Supplier<T> work) {
        for (int attempt = 1; ; attempt++) {
            try {
                return template.execute(status -> work.get());
            } catch (ConcurrencyFailureException | jakarta.persistence.OptimisticLockException e) {
                if (attempt >= ATTEMPTS) throw e;
                try { Thread.sleep(5L * attempt * attempt); } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    public void run(Runnable work) { call(() -> { work.run(); return null; }); }
}
