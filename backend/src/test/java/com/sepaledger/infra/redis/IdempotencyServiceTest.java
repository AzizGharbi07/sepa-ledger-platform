package com.sepaledger.infra.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sepaledger.common.ConflictException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

@ExtendWith(MockitoExtension.class)
class IdempotencyServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOps;

    private IdempotencyService service;
    private UUID tenantId;

    @BeforeEach
    void setUp() {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        service = new IdempotencyService(redisTemplate, new ObjectMapper(), new SimpleMeterRegistry(), 30, 24);
        tenantId = UUID.randomUUID();
    }

    @Test
    void executesOnceAndCachesResponse() {
        String resKey = "idemp:res:" + tenantId + ":k1";
        String lockKey = "idemp:lock:" + tenantId + ":k1";
        when(valueOps.get(resKey)).thenReturn(null);
        when(valueOps.setIfAbsent(eq(lockKey), eq("IN_PROGRESS"), any(Duration.class))).thenReturn(true);

        var result = service.execute(tenantId, "k1", Map.of("amount", 100), Map.class, 201, () -> Map.of("id", "t1"));
        assertThat(result.replayed()).isFalse();
        assertThat(result.status()).isEqualTo(201);
        assertThat(result.body()).containsEntry("id", "t1");
        verify(valueOps).set(eq(resKey), any(String.class), any(Duration.class));
        verify(redisTemplate).delete(lockKey);
    }

    @Test
    void replaysCachedResponseWhenPayloadMatches() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        String payloadJson = mapper.writeValueAsString(Map.of("amount", 100));
        String hash = IdempotencyService.sha256(payloadJson);
        String cached = mapper.writeValueAsString(
            new IdempotencyService.CachedEntry(hash, 201, mapper.writeValueAsString(Map.of("id", "t1")))
        );

        String resKey = "idemp:res:" + tenantId + ":k1";
        when(valueOps.get(resKey)).thenReturn(cached);

        AtomicInteger executions = new AtomicInteger();
        var result = service.execute(tenantId, "k1", Map.of("amount", 100), Map.class, 201, () -> {
            executions.incrementAndGet();
            return Map.of("id", "t2");
        });

        assertThat(result.replayed()).isTrue();
        assertThat(result.body()).containsEntry("id", "t1");
        assertThat(executions.get()).isZero();
    }

    @Test
    void rejectsKeyReuseWithDifferentPayload() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        String hash = IdempotencyService.sha256(mapper.writeValueAsString(Map.of("amount", 100)));
        String cached = mapper.writeValueAsString(
            new IdempotencyService.CachedEntry(hash, 201, mapper.writeValueAsString(Map.of("id", "t1")))
        );

        when(valueOps.get("idemp:res:" + tenantId + ":k1")).thenReturn(cached);

        assertThatThrownBy(() -> service.execute(
            tenantId, "k1", Map.of("amount", 999), Map.class, 201, () -> Map.of("id", "t2")
        ))
            .isInstanceOf(ConflictException.class)
            .hasMessageContaining("different request payload");
    }
}
