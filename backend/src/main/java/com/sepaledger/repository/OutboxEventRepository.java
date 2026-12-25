package com.sepaledger.repository;

import com.sepaledger.domain.OutboxEvent;
import com.sepaledger.domain.OutboxStatus;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {

    @Query(
        value = """
            SELECT * FROM outbox_events
            WHERE status = 'PENDING'
            ORDER BY created_at ASC
            LIMIT :batchSize
            FOR UPDATE SKIP LOCKED
            """,
        nativeQuery = true
    )
    List<OutboxEvent> claimPendingBatch(@Param("batchSize") int batchSize);

    long countByTenantIdAndStatus(UUID tenantId, OutboxStatus status);

    List<OutboxEvent> findTop50ByTenantIdOrderByCreatedAtDesc(UUID tenantId);
}
