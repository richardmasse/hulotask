package io.hulotask.server.execution;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

public interface ExecutionRepository extends JpaRepository<Execution, String>, JpaSpecificationExecutor<Execution> {
    /** Lightweight view for the dispatcher: never loads the definition snapshot. */
    record Queued(String id, String workflowId, String parentExecutionId, Integer concurrencyLimit) {}

    /** Serializes every state transition of one execution, across threads and instances. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from Execution e where e.id = :id")
    Optional<Execution> lockById(@Param("id") String id);

    @Query("select new io.hulotask.server.execution.ExecutionRepository$Queued(e.id, e.workflowId, e.parentExecutionId, e.concurrencyLimit) "
         + "from Execution e where e.status = io.hulotask.server.execution.ExecutionStatus.QUEUED order by e.createdAt, e.id")
    List<Queued> findQueued(Pageable page);

    @Query("select e.workflowId, count(e) from Execution e where e.status = io.hulotask.server.execution.ExecutionStatus.RUNNING "
         + "and e.parentExecutionId is null group by e.workflowId")
    List<Object[]> countRunningRootsByWorkflow();

    @Query("select e from Execution e where e.status = io.hulotask.server.execution.ExecutionStatus.RUNNING and not exists "
         + "(select t.id from TaskRun t where t.executionId = e.id and t.status in "
         + "(io.hulotask.server.execution.TaskStatus.PENDING, io.hulotask.server.execution.TaskStatus.READY, io.hulotask.server.execution.TaskStatus.RUNNING))")
    List<Execution> findRunningWithoutActiveTasks();

    List<Execution> findByStatusIn(List<ExecutionStatus> statuses);
    boolean existsByWorkflowIdAndStatusIn(String workflowId, List<ExecutionStatus> statuses);
    List<Execution> findByParentExecutionId(String id);
    boolean existsByWorkflowIdAndScheduledFor(String workflowId, Instant scheduledFor);
    boolean existsByOccurrenceKey(String occurrenceKey);
}
