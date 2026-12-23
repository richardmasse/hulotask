package io.hulotask.server.agent;

import java.time.Instant;
import java.util.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.transaction.annotation.Transactional;

public interface AgentTokenRepository extends JpaRepository<AgentToken, String> {
    Optional<AgentToken> findByTokenHash(String tokenHash);
    List<AgentToken> findAllByOrderByCreatedAtAsc();
    @Transactional @Modifying @Query("update AgentToken t set t.lastUsedAt = :at where t.id = :id")
    void touch(String id, Instant at);
}
