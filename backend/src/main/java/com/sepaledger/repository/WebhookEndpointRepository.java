package com.sepaledger.repository;

import com.sepaledger.domain.WebhookEndpoint;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WebhookEndpointRepository extends JpaRepository<WebhookEndpoint, UUID> {

    List<WebhookEndpoint> findAllByTenantIdOrderByCreatedAtDesc(UUID tenantId);

    List<WebhookEndpoint> findAllByTenantIdAndActiveTrue(UUID tenantId);

    Optional<WebhookEndpoint> findByTenantIdAndTargetUrl(UUID tenantId, String targetUrl);
}
