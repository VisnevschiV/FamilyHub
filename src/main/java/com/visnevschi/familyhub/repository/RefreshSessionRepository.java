package com.visnevschi.familyhub.repository;

import java.util.Optional;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import com.visnevschi.familyhub.dbenitity.RefreshSession;

public interface RefreshSessionRepository extends JpaRepository<RefreshSession, Long> {
    // Hold the session lock until rotation commits, so a token is consumed only once.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<RefreshSession> findByToken(String token);
}