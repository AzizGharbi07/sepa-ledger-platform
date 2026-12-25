package com.sepaledger.messaging;

import com.sepaledger.domain.WebhookDelivery;
import com.sepaledger.domain.WebhookDeliveryStatus;
import com.sepaledger.domain.WebhookEndpoint;
import com.sepaledger.repository.WebhookDeliveryRepository;
import com.sepaledger.repository.WebhookEndpointRepository;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

/**
 * Dispatches signed HMAC-SHA256 webhook callbacks for processed domain events and records delivery audits.
 */
@Service
public class WebhookDispatcherService {

    private static final Logger log = LoggerFactory.getLogger(WebhookDispatcherService.class);

    public static final String HEADER_SIGNATURE = "X-SEPA-Signature";
    public static final String HEADER_TIMESTAMP = "X-SEPA-Timestamp";
    public static final String HEADER_EVENT_ID = "X-SEPA-Event-Id";
    public static final String HEADER_EVENT_TYPE = "X-SEPA-Event-Type";

    private final WebhookEndpointRepository endpointRepository;
    private final WebhookDeliveryRepository deliveryRepository;
    private final RestClient restClient;

    public WebhookDispatcherService(
        WebhookEndpointRepository endpointRepository,
        WebhookDeliveryRepository deliveryRepository
    ) {
        this.endpointRepository = endpointRepository;
        this.deliveryRepository = deliveryRepository;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(3000);
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    public void dispatch(UUID tenantId, UUID eventId, String eventType, String payloadJson) {
        List<WebhookEndpoint> endpoints = endpointRepository.findAllByTenantIdAndActiveTrue(tenantId);
        for (WebhookEndpoint endpoint : endpoints) {
            deliverToEndpoint(endpoint, eventId, eventType, payloadJson);
        }
    }

    private void deliverToEndpoint(WebhookEndpoint endpoint, UUID eventId, String eventType, String payloadJson) {
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        String signature = HmacSigner.sign(endpoint.getSigningSecret(), timestamp, payloadJson);

        Integer statusCode = null;
        WebhookDeliveryStatus deliveryStatus = WebhookDeliveryStatus.FAILED;
        String errorMessage = null;

        try {
            ResponseEntity<Void> response = restClient.post()
                .uri(endpoint.getTargetUrl())
                .contentType(MediaType.APPLICATION_JSON)
                .header(HEADER_SIGNATURE, signature)
                .header(HEADER_TIMESTAMP, timestamp)
                .header(HEADER_EVENT_ID, eventId.toString())
                .header(HEADER_EVENT_TYPE, eventType)
                .body(payloadJson)
                .retrieve()
                .toBodilessEntity();

            statusCode = response.getStatusCode().value();
            if (response.getStatusCode().is2xxSuccessful()) {
                deliveryStatus = WebhookDeliveryStatus.DELIVERED;
            } else {
                errorMessage = "Non-2xx response: " + statusCode;
            }
        } catch (Exception ex) {
            errorMessage = ex.getMessage();
            if (errorMessage != null && errorMessage.length() > 500) {
                errorMessage = errorMessage.substring(0, 500);
            }
            log.warn("Webhook delivery failed for endpoint {} event {}: {}", endpoint.getId(), eventId, errorMessage);
        }

        deliveryRepository.save(new WebhookDelivery(
            UUID.randomUUID(),
            endpoint.getTenantId(),
            endpoint.getId(),
            eventId,
            eventType,
            signature,
            statusCode,
            deliveryStatus,
            errorMessage,
            1,
            Instant.now()
        ));
    }
}
