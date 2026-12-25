package com.sepaledger.repository;

import com.sepaledger.domain.TransferRequest;
import com.sepaledger.domain.TransferStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TransferRequestRepository extends JpaRepository<TransferRequest, UUID> {

    List<TransferRequest> findAllByTenantIdOrderByCreatedAtDesc(UUID tenantId);

    List<TransferRequest> findAllByTenantIdAndStatusOrderByCreatedAtDesc(UUID tenantId, TransferStatus status);

    Optional<TransferRequest> findByIdAndTenantId(UUID id, UUID tenantId);

    Optional<TransferRequest> findByTenantIdAndIdempotencyKey(UUID tenantId, String idempotencyKey);

    @Query("""
        SELECT COALESCE(SUM(t.amount), 0)
        FROM TransferRequest t
        WHERE t.tenantId = :tenantId
          AND t.status IN :statuses
          AND t.createdAt >= :since
        """)
    BigDecimal sumAmountSince(
        @Param("tenantId") UUID tenantId,
        @Param("statuses") Collection<TransferStatus> statuses,
        @Param("since") Instant since
    );
}
