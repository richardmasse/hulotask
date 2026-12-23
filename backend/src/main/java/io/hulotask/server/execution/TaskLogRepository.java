package io.hulotask.server.execution;

import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TaskLogRepository extends JpaRepository<TaskLog, Long> {
    List<TaskLog> findByTaskRunIdInOrderByIdAsc(Collection<String> taskRunIds);
}
