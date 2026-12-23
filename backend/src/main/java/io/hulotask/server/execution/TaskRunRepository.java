package io.hulotask.server.execution;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

public interface TaskRunRepository extends JpaRepository<TaskRun, String> {
    List<TaskRun> findByExecutionIdOrderByPositionAsc(String executionId);

    @Query("select t.executionId from TaskRun t where t.id = :id")
    Optional<String> findExecutionId(@Param("id") String id);

    @Query("select t from TaskRun t where t.status = io.hulotask.server.execution.TaskStatus.RUNNING and t.type <> 'subflow' and t.leaseUntil < :now")
    List<TaskRun> findExpiredLeases(@Param("now") Instant now);

    @Query("select t from TaskRun t where t.status = io.hulotask.server.execution.TaskStatus.RUNNING")
    List<TaskRun> findRunning();

    @Query("select count(t) from TaskRun t where t.status = io.hulotask.server.execution.TaskStatus.RUNNING and t.job = :job")
    long countRunningJob(@Param("job") String job);

    /** Extends the lease of the tasks a worker still runs. Deliberately does not bump the version. */
    @Modifying
    @Query("update TaskRun t set t.leaseUntil = :until where t.id in :ids and t.workerId = :worker "
         + "and t.status = io.hulotask.server.execution.TaskStatus.RUNNING")
    int extendLeases(@Param("ids") Collection<String> ids, @Param("worker") String worker, @Param("until") Instant until);

    /** Tasks a worker must stop: cancelled, timed out, finished elsewhere or reassigned. */
    @Query("select t.id from TaskRun t where t.id in :ids and (t.cancelRequested = true "
         + "or t.status <> io.hulotask.server.execution.TaskStatus.RUNNING or t.workerId <> :worker)")
    List<String> findToStop(@Param("ids") Collection<String> ids, @Param("worker") String worker);
}
