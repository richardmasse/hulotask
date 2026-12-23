package io.hulotask.server.schedule;
import org.springframework.data.jpa.repository.JpaRepository;
public interface ScheduleRepository extends JpaRepository<ScheduleDefinition,String>{}
