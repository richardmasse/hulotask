package io.hulotask.server.workflow;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WorkflowRepository extends JpaRepository<Workflow, String> {
    List<Workflow> findByEnabledTrueAndNextFireLessThanEqual(Instant now);
    boolean existsByNamespace(String namespace);
}
