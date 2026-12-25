package com.sepaledger.security;

import com.sepaledger.common.ResourceNotFoundException;
import com.sepaledger.domain.Tenant;
import com.sepaledger.repository.TenantRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Issues real RS256-signed JWTs for local development, demos, and automated tests.
 * Completely disabled when {@code app.security.mode=oidc} (Keycloak production mode).
 */
@RestController
@RequestMapping("/api/v1/auth")
@ConditionalOnProperty(name = "app.security.mode", havingValue = "local-jwt", matchIfMissing = true)
@Tag(name = "Auth (Local Dev JWT)", description = "Disabled automatically in Keycloak OIDC mode")
public class DevTokenController {

    private final JwtEncoder jwtEncoder;
    private final TenantRepository tenantRepository;
    private final String issuer;
    private final long ttlSeconds;

    public DevTokenController(
        JwtEncoder jwtEncoder,
        TenantRepository tenantRepository,
        @Value("${app.security.jwt-issuer:sepa-ledger-local}") String issuer,
        @Value("${app.security.token-ttl-seconds:3600}") long ttlSeconds
    ) {
        this.jwtEncoder = jwtEncoder;
        this.tenantRepository = tenantRepository;
        this.issuer = issuer;
        this.ttlSeconds = ttlSeconds;
    }

    public record TokenRequest(
        @NotBlank(message = "tenantSlug is required") String tenantSlug,
        @NotBlank(message = "userId is required") String userId,
        @NotEmpty(message = "at least one role is required") Set<String> roles
    ) {
    }

    public record TokenResponse(
        String accessToken,
        String tokenType,
        long expiresIn,
        String tenantId,
        String tenantSlug,
        String userId,
        Set<String> roles
    ) {
    }

    public record PersonaOption(
        String label,
        String tenantSlug,
        String tenantName,
        String userId,
        Set<String> roles
    ) {
    }

    @PostMapping("/dev-token")
    @Operation(summary = "Issue a signed RS256 JWT for a tenant persona (local-jwt mode only)")
    public TokenResponse issueToken(@Valid @RequestBody TokenRequest request) {
        Tenant tenant = tenantRepository.findBySlug(request.tenantSlug())
            .orElseThrow(() -> new ResourceNotFoundException(
                "TENANT_NOT_FOUND",
                "Unknown tenant slug: " + request.tenantSlug()
            ));

        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(ttlSeconds);

        JwtClaimsSet claims = JwtClaimsSet.builder()
            .issuer(issuer)
            .subject(request.userId())
            .issuedAt(now)
            .expiresAt(expiresAt)
            .claim("tenant_id", tenant.getId().toString())
            .claim("tenant_slug", tenant.getSlug())
            .claim("roles", request.roles())
            .build();

        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).build();
        String token = jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();

        return new TokenResponse(
            token,
            "Bearer",
            ttlSeconds,
            tenant.getId().toString(),
            tenant.getSlug(),
            request.userId(),
            request.roles()
        );
    }

    @GetMapping("/personas")
    @Operation(summary = "List seeded corporate tenants and demo personas")
    public List<PersonaOption> listPersonas() {
        return List.of(
            new PersonaOption(
                "Alice (Employee) — Acme GmbH",
                "acme-gmbh",
                "Acme Robotics GmbH (Darmstadt)",
                "alice@acme.de",
                Set.of("EMPLOYEE")
            ),
            new PersonaOption(
                "Bob (Manager) — Acme GmbH",
                "acme-gmbh",
                "Acme Robotics GmbH (Darmstadt)",
                "bob@acme.de",
                Set.of("MANAGER")
            ),
            new PersonaOption(
                "Clara (Finance Admin) — Acme GmbH",
                "acme-gmbh",
                "Acme Robotics GmbH (Darmstadt)",
                "clara@acme.de",
                Set.of("FINANCE_ADMIN")
            ),
            new PersonaOption(
                "Jonas (Employee) — Rhein FinTech AG",
                "rhein-fintech-ag",
                "Rhein-Main FinTech AG (Frankfurt)",
                "jonas@rhein-fintech.de",
                Set.of("EMPLOYEE")
            ),
            new PersonaOption(
                "Elena (Manager) — Rhein FinTech AG",
                "rhein-fintech-ag",
                "Rhein-Main FinTech AG (Frankfurt)",
                "elena@rhein-fintech.de",
                Set.of("MANAGER")
            ),
            new PersonaOption(
                "Markus (Finance Admin) — Rhein FinTech AG",
                "rhein-fintech-ag",
                "Rhein-Main FinTech AG (Frankfurt)",
                "markus@rhein-fintech.de",
                Set.of("FINANCE_ADMIN")
            )
        );
    }
}
