package com.sepaledger.repository;

import com.sepaledger.domain.Account;
import com.sepaledger.domain.AccountType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AccountRepository extends JpaRepository<Account, UUID> {

    List<Account> findAllByTenantIdOrderByCreatedAtAsc(UUID tenantId);

    Optional<Account> findByIdAndTenantId(UUID id, UUID tenantId);

    Optional<Account> findByTenantIdAndType(UUID tenantId, AccountType type);

    Optional<Account> findByTenantIdAndAccountNumber(UUID tenantId, String accountNumber);
}
