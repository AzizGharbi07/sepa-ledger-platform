package com.sepaledger.api;

import com.sepaledger.domain.WebhookDelivery;
import com.sepaledger.domain.WebhookDeliveryStatus;
import com.sepaledger.domain.WebhookEndpoint;
import com.sepaledger.repository.WebhookDeliveryRepository;
import com.sepaledger.repository.WebhookEndpointRepository;
import com.sepaledger.security.TenantContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/webhooks")
@Tag(name = "Webhooks", description = "HMAC-SHA256 webhook subscriptions and delivery logs")
public class WebhookController {

    private final WebhookEndpointRepository endpointRepository;
    private final WebhookDeliveryRepository deliveryRepository;

    public WebhookController(
        WebhookEndpointRepository endpointRepository,
        WebhookDeliveryRepository deliveryRepository
    ) {
        this.endpointRepository = endpointRepository;
        this.deliveryRepository = deliveryRepository;
    }

    public record CreateWebhookRequest(
        @NotBlank(message = "targetUrl is required") @Size(max = 512) String targetUrl,
        @NotBlank(message = "signingSecret is required") @Size(min = 8, max = 128) String signingSecret,
        @Size(max = 160) String description
    ) {
    }

    public record WebhookEndpointView(
        UUID id,
        String targetUrl,
        String description,
        boolean active,
        Instant createdAt
    ) {
        static WebhookEndpointView from(WebhookEndpoint e) {
            return new WebhookEndpointView(e.getId(), e.getTargetUrl(), e.getDescription(), e.isActive(), e.getCreatedAt());
        }
    }

    public record WebhookDeliveryView(
        UUID id,
        UUID endpointId,
        UUID eventId,
        String eventType,
        String signature,
        Integer httpStatus,
        WebhookDeliveryStatus status,
        String errorMessage,
        Instant deliveredAt
    ) {
        static WebhookDeliveryView from(WebhookDelivery d) {
            return new WebhookDeliveryView(
                d.getId(),
                d.getEndpointId(),
                d.getEventId(),
                d.getEventType(),
                d.getSignature(),
                d.getHttpStatus(),
                d.getStatus(),
                d.getErrorMessage(),
                d.getDeliveredAt()
            );
        }
    }

    @GetMapping
    @Operation(summary = "List registered webhook endpoints (signing secrets are never returned)")
    public List<WebhookEndpointView> listEndpoints() {
        var principal = TenantContext.current();
        return endpointRepository.findAllByTenantIdOrderByCreatedAtDesc(principal.tenantId()).stream()
            .map(WebhookEndpointView::from)
            .toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('FINANCE_ADMIN')")
    @Operation(summary = "Register a new HMAC-SHA256 webhook endpoint (FINANCE_ADMIN only)")
    public WebhookEndpointView createEndpoint(@Valid @RequestBody CreateWebhookRequest request) {
        var principal = TenantContext.current();
        WebhookEndpoint endpoint = new WebhookEndpoint(
            UUID.randomUUID(),
            principal.tenantId(),
            request.targetUrl().trim(),
            request.signingSecret(),
            request.description() == null ? "" : request.description().trim(),
            true,
            Instant.now()
        );
        return WebhookEndpointView.from(endpointRepository.save(endpoint));
    }

    @GetMapping("/deliveries")
    @Operation(summary = "List recent HMAC-signed webhook delivery receipts")
    public List<WebhookDeliveryView> listDeliveries() {
        var principal = TenantContext.current();
        return deliveryRepository.findTop100ByTenantIdOrderByDeliveredAtDesc(principal.tenantId()).stream()
            .map(WebhookDeliveryView::from)
            .toList();
    }
}
