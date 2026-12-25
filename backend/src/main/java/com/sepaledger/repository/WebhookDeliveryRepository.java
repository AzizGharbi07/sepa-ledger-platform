package com.sepaledger.repository;

import com.sepaledger.domain.WebhookDelivery;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WebhookDeliveryRepository extends JpaRepository<WebhookDelivery, UUID> {

    List<WebhookDelivery> findTop100ByTenantIdOrderByDeliveredAtDesc(UUID tenantId);
}
