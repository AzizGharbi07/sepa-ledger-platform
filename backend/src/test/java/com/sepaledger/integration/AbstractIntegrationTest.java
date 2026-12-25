package com.sepaledger.integration;

import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Shared Testcontainers base spinning up real PostgreSQL 16, Redis 7, and Apache Kafka (KRaft).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
    "app.security.mode=local-jwt",
    "app.outbox.poll-interval-ms=200",
    "app.rate-limit.enabled=true",
    "app.rate-limit.requests-per-minute=500",
    "app.seed.enabled=true"
})
public abstract class AbstractIntegrationTest {

    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
        .withDatabaseName("sepa_ledger")
        .withUsername("sepa_admin")
        .withPassword("sepa_test_pw");

    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
        .withExposedPorts(6379);

    @ServiceConnection
    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka-native:3.8.0"));

    static {
        POSTGRES.start();
        REDIS.start();
        KAFKA.start();
    }

    @LocalServerPort
    protected int port;

    @Autowired
    protected TestRestTemplate restTemplate;

    protected String issueToken(String tenantSlug, String userId, Set<String> roles) {
        Map<String, Object> body = Map.of(
            "tenantSlug", tenantSlug,
            "userId", userId,
            "roles", roles
        );
        ResponseEntity<Map> response = restTemplate.postForEntity("/api/v1/auth/dev-token", body, Map.class);
        if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
            throw new IllegalStateException("Failed to issue dev token: " + response.getStatusCode());
        }
        return response.getBody().get("accessToken").toString();
    }

    protected HttpHeaders bearerHeaders(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    protected <T> HttpEntity<T> jsonEntity(T body, String token) {
        return new HttpEntity<>(body, bearerHeaders(token));
    }

    protected String findOperatingAccountId(String token) {
        ResponseEntity<Map[]> resp = restTemplate.exchange(
            "/api/v1/accounts",
            org.springframework.http.HttpMethod.GET,
            new HttpEntity<>(bearerHeaders(token)),
            Map[].class
        );
        for (Map account : resp.getBody()) {
            if ("OPERATING".equals(account.get("type"))) {
                return account.get("id").toString();
            }
        }
        throw new IllegalStateException("No OPERATING account found");
    }
}
