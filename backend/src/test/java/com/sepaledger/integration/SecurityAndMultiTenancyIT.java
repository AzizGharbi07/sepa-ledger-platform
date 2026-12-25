package com.sepaledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class SecurityAndMultiTenancyIT extends AbstractIntegrationTest {

    @Test
    void rejectsUnauthenticatedRequests() {
        ResponseEntity<String> resp = restTemplate.getForEntity("/api/v1/accounts", String.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void enforcesRbacAndFourEyesAndCrossTenantIsolation() {
        String acmeEmployee = issueToken("acme-gmbh", "alice@acme.de", Set.of("EMPLOYEE"));
        String acmeManagerSelf = issueToken("acme-gmbh", "alice@acme.de", Set.of("MANAGER"));
        String rheinAdmin = issueToken("rhein-fintech-ag", "markus@rhein-fintech.de", Set.of("FINANCE_ADMIN"));

        String acmeAccountId = findOperatingAccountId(acmeEmployee);
        var headers = bearerHeaders(acmeEmployee);
        headers.set("Idempotency-Key", "sec-it-" + UUID.randomUUID());

        ResponseEntity<Map> created = restTemplate.exchange(
            "/api/v1/transfers",
            HttpMethod.POST,
            new HttpEntity<>(Map.of(
                "sourceAccountId", acmeAccountId,
                "beneficiaryName", "Security Vendor",
                "beneficiaryIban", "DE89370400440532013000",
                "amount", new BigDecimal("500.00"),
                "currency", "EUR",
                "remittanceInfo", "RBAC test"
            ), headers),
            Map.class
        );
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String transferId = created.getBody().get("id").toString();

        // Employee cannot approve -> 403 Forbidden
        ResponseEntity<String> empApprove = restTemplate.exchange(
            "/api/v1/transfers/" + transferId + "/approve",
            HttpMethod.POST,
            jsonEntity(Map.of("comment", "nope"), acmeEmployee),
            String.class
        );
        assertThat(empApprove.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // Same initiator holding MANAGER cannot self-approve -> 409 FOUR_EYES_VIOLATION
        ResponseEntity<String> selfApprove = restTemplate.exchange(
            "/api/v1/transfers/" + transferId + "/approve",
            HttpMethod.POST,
            jsonEntity(Map.of("comment", "self"), acmeManagerSelf),
            String.class
        );
        assertThat(selfApprove.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(selfApprove.getBody()).contains("FOUR_EYES_VIOLATION");

        // Tenant B cannot read Tenant A transfer -> 404 Not Found
        ResponseEntity<String> crossRead = restTemplate.exchange(
            "/api/v1/transfers/" + transferId,
            HttpMethod.GET,
            new HttpEntity<>(bearerHeaders(rheinAdmin)),
            String.class
        );
        assertThat(crossRead.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // Tenant B cannot approve Tenant A transfer -> 404 Not Found
        ResponseEntity<String> crossApprove = restTemplate.exchange(
            "/api/v1/transfers/" + transferId + "/approve",
            HttpMethod.POST,
            jsonEntity(Map.of("comment", "cross"), rheinAdmin),
            String.class
        );
        assertThat(crossApprove.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
}
