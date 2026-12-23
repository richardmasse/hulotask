package io.hulotask.server.security;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
public interface SessionRepository extends JpaRepository<UserSession,String>{
    @Transactional void deleteByUsername(String username);
    @Transactional void deleteByExpiresAtBefore(Instant instant);
}
