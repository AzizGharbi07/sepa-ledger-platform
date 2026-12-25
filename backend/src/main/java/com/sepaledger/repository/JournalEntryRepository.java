package com.sepaledger.repository;

import com.sepaledger.domain.JournalEntry;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface JournalEntryRepository extends JpaRepository<JournalEntry, UUID> {

    List<JournalEntry> findAllByTenantIdOrderByPostedAtDesc(UUID tenantId);

    Optional<JournalEntry> findByIdAndTenantId(UUID id, UUID tenantId);

    Optional<JournalEntry> findByTenantIdAndIdempotencyKey(UUID tenantId, String idempotencyKey);

    long countByTenantId(UUID tenantId);
}
