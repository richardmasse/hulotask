package io.hulotask.server.engine;

import io.hulotask.server.agent.AgentInstanceRepository;
import io.hulotask.server.execution.Execution;
import io.hulotask.server.execution.ExecutionRepository;
import io.hulotask.server.execution.TaskRun;
import io.hulotask.server.execution.TaskRunRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Recovers from failures: expired leases (lost workers), attempts that outlive their timeout,
 * subflows that finished or timed out, and executions left unfinished by a crash. Every action is
 * an idempotent coordinator transition, so running it on several instances is safe.
 */
@Component
public class Reaper {
    private static final Logger log = LoggerFactory.getLogger(Reaper.class);
    private static final int TIMEOUT_GRACE_SECONDS = 30;
    private final TaskRunRepository tasks;
    private final ExecutionRepository executions;
    private final AgentInstanceRepository agents;
    private final Coordinator coordinator;
    private int pass;

    public Reaper(TaskRunRepository tasks, ExecutionRepository executions, AgentInstanceRepository agents, Coordinator coordinator) {
        this.tasks = tasks; this.executions = executions; this.agents = agents; this.coordinator = coordinator;
    }

    @Scheduled(fixedDelay = 2000, initialDelay = 2000)
    public void reap() {
        Instant now = Instant.now();
        try {
            for (TaskRun state : tasks.findExpiredLeases(now)) coordinator.expire(state.id);
            for (TaskRun state : tasks.findRunning()) {
                boolean late = state.claimedAt != null && state.claimedAt.plusSeconds(state.timeoutSeconds).isBefore(now);
                if ("subflow".equals(state.type)) {
                    Execution child = state.childExecutionId == null ? null : executions.findById(state.childExecutionId).orElse(null);
                    if (child == null || !child.status.active()) coordinator.subflowFinished(state.id);
                    else if (late) coordinator.timeout(state.id);
                } else if (late && state.claimedAt.plusSeconds(state.timeoutSeconds + TIMEOUT_GRACE_SECONDS).isBefore(now)) {
                    coordinator.timeout(state.id);
                }
            }
            if (++pass % 15 == 0) {
                for (Execution run : executions.findRunningWithoutActiveTasks()) coordinator.finalizeIfDone(run.id);
                agents.deleteStale(now.minus(1, ChronoUnit.DAYS));
            }
        } catch (RuntimeException e) {
            log.warn("Reaper pass failed", e);
        }
    }
}
