package com.sepaledger.repository;

import com.sepaledger.domain.LedgerPosting;
import com.sepaledger.domain.PostingDirection;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LedgerPostingRepository extends JpaRepository<LedgerPosting, UUID> {

    List<LedgerPosting> findAllByJournalEntryIdOrderByCreatedAtAsc(UUID journalEntryId);

    List<LedgerPosting> findAllByTenantIdOrderByCreatedAtDesc(UUID tenantId);

    long countByTenantId(UUID tenantId);

    @Query("""
        SELECT COALESCE(SUM(p.amount), 0)
        FROM LedgerPosting p
        WHERE p.tenantId = :tenantId AND p.direction = :direction
        """)
    BigDecimal sumByTenantAndDirection(
        @Param("tenantId") UUID tenantId,
        @Param("direction") PostingDirection direction
    );
}
