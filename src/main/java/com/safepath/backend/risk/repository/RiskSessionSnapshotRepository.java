package com.safepath.backend.risk.repository;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import com.safepath.backend.risk.entity.RiskSessionSnapshot;

import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RiskSessionSnapshotRepository extends JpaRepository<RiskSessionSnapshot, UUID> {
    Slice<RiskSessionSnapshot> findByUserId(Long userId, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM RiskSessionSnapshot s WHERE s.id = :id")
    Optional<RiskSessionSnapshot> findForUpdateById(@Param("id") UUID id);

    @Modifying
    @Query("""
            UPDATE RiskSessionSnapshot s
            SET s.status = :status, s.endedAt = COALESCE(s.endedAt, :endedAt), s.updatedAt = :endedAt
            WHERE s.id = :id AND s.userId = :userId AND (s.endedAt IS NULL OR s.status <> :status)
            """)
    int markEnded(@Param("id") UUID id, @Param("userId") long userId,
            @Param("status") String status, @Param("endedAt") LocalDateTime endedAt);

    /** ON CONFLICT never replaces a row another request already inserted. */
    @Modifying
    @Query(value = """
            INSERT INTO safe_return_sessions (id, user_id, status, started_at, created_at, updated_at)
            VALUES (:id, :userId, 'ACTIVE', :startedAt, :now, :now)
            ON CONFLICT (id) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("id") UUID id, @Param("userId") Long userId,
            @Param("startedAt") LocalDateTime startedAt, @Param("now") LocalDateTime now);
}
