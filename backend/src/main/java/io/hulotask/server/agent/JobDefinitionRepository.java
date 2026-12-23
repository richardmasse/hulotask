package io.hulotask.server.agent;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface JobDefinitionRepository extends JpaRepository<JobDefinition, String> {
    List<JobDefinition> findByWorkerGroup(String workerGroup);
    List<JobDefinition> findByNamespace(String namespace);
}
