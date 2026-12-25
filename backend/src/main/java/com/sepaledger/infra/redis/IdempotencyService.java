package com.sepaledger.infra.redis;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sepaledger.common.ConflictException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Provides atomic Redis-backed idempotency locking and response replay protection.
 * Rejects key reuse when the canonical request payload hash differs.
 */
@Service
public class IdempotencyService {

    private static final String LOCK_PREFIX = "idemp:lock:";
    private static final String RESPONSE_PREFIX = "idemp:res:";

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final Duration lockTtl;
    private final Duration responseTtl;
    private final Counter replayCounter;

    public IdempotencyService(
        StringRedisTemplate redisTemplate,
        ObjectMapper objectMapper,
        MeterRegistry meterRegistry,
        @Value("${app.idempotency.lock-ttl-seconds:30}") long lockTtlSeconds,
        @Value("${app.idempotency.response-ttl-hours:24}") long responseTtlHours
    ) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.lockTtl = Duration.ofSeconds(lockTtlSeconds);
        this.responseTtl = Duration.ofHours(responseTtlHours);
        this.replayCounter = Counter.builder("sepa.idempotency.replays")
            .description("Number of idempotent API responses replayed from Redis")
            .register(meterRegistry);
    }

    public record CachedEntry(String payloadHash, int status, String bodyJson) {
    }

    public record ExecutionResult<T>(T body, int status, boolean replayed) {
    }

    public <T> ExecutionResult<T> execute(
        UUID tenantId,
        String idempotencyKey,
        Object requestPayload,
        Class<T> responseType,
        int successStatus,
        Supplier<T> operation
    ) {
        String scope = tenantId + ":" + idempotencyKey;
        String lockKey = LOCK_PREFIX + scope;
        String responseKey = RESPONSE_PREFIX + scope;
        String payloadHash = sha256(serialize(requestPayload));

        String cachedJson = redisTemplate.opsForValue().get(responseKey);
        if (cachedJson != null) {
            return replayOrThrow(cachedJson, payloadHash, responseType);
        }

        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(lockKey, "IN_PROGRESS", lockTtl);
        if (!Boolean.TRUE.equals(acquired)) {
            String racedJson = redisTemplate.opsForValue().get(responseKey);
            if (racedJson != null) {
                return replayOrThrow(racedJson, payloadHash, responseType);
            }
            throw new ConflictException(
                "IDEMPOTENCY_IN_PROGRESS",
                "Another request with the same Idempotency-Key is currently being processed"
            );
        }

        try {
            T result = operation.get();
            CachedEntry entry = new CachedEntry(payloadHash, successStatus, serialize(result));
            redisTemplate.opsForValue().set(responseKey, serialize(entry), responseTtl);
            return new ExecutionResult<>(result, successStatus, false);
        } finally {
            redisTemplate.delete(lockKey);
        }
    }

    private <T> ExecutionResult<T> replayOrThrow(String cachedJson, String payloadHash, Class<T> responseType) {
        CachedEntry entry = deserialize(cachedJson, CachedEntry.class);
        if (!entry.payloadHash().equals(payloadHash)) {
            throw new ConflictException(
                "IDEMPOTENCY_PAYLOAD_MISMATCH",
                "Idempotency-Key was already used with a different request payload"
            );
        }
        replayCounter.increment();
        return new ExecutionResult<>(deserialize(entry.bodyJson(), responseType), entry.status(), true);
    }

    private String serialize(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize idempotency payload", ex);
        }
    }

    private <T> T deserialize(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to deserialize cached idempotency response", ex);
        }
    }

    static String sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
