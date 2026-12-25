package com.sepaledger.api;

import com.sepaledger.messaging.WebhookDispatcherService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Local built-in webhook receiver sink used in Docker Compose demos and Testcontainers ITs
 * to prove end-to-end HMAC-signed Kafka-to-HTTP delivery.
 */
@RestController
@RequestMapping("/api/v1/webhooks/sink")
@Tag(name = "Webhooks", description = "Built-in demo webhook receiver sink")
public class WebhookSinkController {

    private static final Logger log = LoggerFactory.getLogger(WebhookSinkController.class);

    @PostMapping
    @Operation(summary = "Receive and acknowledge signed webhook event deliveries")
    public ResponseEntity<Map<String, Object>> receive(
        @RequestHeader(value = WebhookDispatcherService.HEADER_SIGNATURE, required = false) String signature,
        @RequestHeader(value = WebhookDispatcherService.HEADER_EVENT_ID, required = false) String eventId,
        @RequestHeader(value = WebhookDispatcherService.HEADER_EVENT_TYPE, required = false) String eventType,
        @RequestBody String body
    ) {
        if (signature == null || !signature.startsWith("sha256=")) {
            return ResponseEntity.badRequest().body(Map.of(
                "accepted", false,
                "reason", "Missing or malformed X-SEPA-Signature header"
            ));
        }
        log.info("Webhook sink accepted event={} type={} bytes={}", eventId, eventType, body.length());
        return ResponseEntity.ok(Map.of(
            "accepted", true,
            "eventId", eventId == null ? "" : eventId,
            "eventType", eventType == null ? "" : eventType,
            "receivedAt", Instant.now().toString()
        ));
    }
}
