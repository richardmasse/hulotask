package io.hulotask.server.agent;

import java.time.Instant;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface AgentInstanceRepository extends JpaRepository<AgentInstance, String> {
    @Transactional @Modifying
    @Query("update AgentInstance a set a.lastSeen = :now where a.id = :id")
    int touch(@Param("id") String id, @Param("now") Instant now);

    @Transactional @Modifying
    @Query("delete from AgentInstance a where a.lastSeen < :before")
    int deleteStale(@Param("before") Instant before);

    boolean existsByWorkerGroupAndLastSeenAfter(String workerGroup, Instant after);
}
