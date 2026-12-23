package io.hulotask.server.schedule;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ScheduleBindingRepository extends JpaRepository<ScheduleBinding, String> {
    List<ScheduleBinding> findByWorkflowId(String workflowId);
    List<ScheduleBinding> findByScheduleId(String scheduleId);

    @Query("select b from ScheduleBinding b where b.nextFire <= :now")
    List<ScheduleBinding> findDue(@Param("now") Instant now);
}
