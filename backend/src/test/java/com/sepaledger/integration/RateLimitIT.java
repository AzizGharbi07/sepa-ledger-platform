package com.sepaledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = {
    "app.rate-limit.enabled=true",
    "app.rate-limit.requests-per-minute=5"
})
class RateLimitIT extends AbstractIntegrationTest {

    @Test
    void enforcesPerTenantRedisRateLimitWith429() {
        String token = issueToken("acme-gmbh", "alice@acme.de", Set.of("EMPLOYEE"));
        boolean saw429 = false;
        for (int i = 0; i < 12; i++) {
            ResponseEntity<String> resp = restTemplate.exchange(
                "/api/v1/tenants/me",
                HttpMethod.GET,
                new HttpEntity<>(bearerHeaders(token)),
                String.class
            );
            if (resp.getStatusCode() == HttpStatus.TOO_MANY_REQUESTS) {
                assertThat(resp.getBody()).contains("RATE_LIMIT_EXCEEDED");
                saw429 = true;
                break;
            }
            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(resp.getHeaders().getFirst("X-RateLimit-Limit")).isEqualTo("5");
        }
        assertThat(saw429).isTrue();
    }
}
