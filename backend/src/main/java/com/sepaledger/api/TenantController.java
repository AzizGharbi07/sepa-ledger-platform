package com.sepaledger.api;

import com.sepaledger.common.ResourceNotFoundException;
import com.sepaledger.domain.Tenant;
import com.sepaledger.repository.TenantRepository;
import com.sepaledger.security.TenantContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/tenants")
@Tag(name = "Tenants", description = "Active tenant configuration & approval thresholds")
public class TenantController {

    private final TenantRepository tenantRepository;

    public TenantController(TenantRepository tenantRepository) {
        this.tenantRepository = tenantRepository;
    }

    public record TenantMeResponse(
        UUID id,
        String slug,
        String name,
        String defaultCurrency,
        BigDecimal dualApprovalThreshold,
        BigDecimal dailyTransferLimit,
        String currentUserId,
        Set<String> currentRoles,
        Instant createdAt
    ) {
    }

    @GetMapping("/me")
    @Operation(summary = "Return the authenticated caller's tenant policy and active roles")
    public TenantMeResponse me() {
        var principal = TenantContext.current();
        Tenant tenant = tenantRepository.findById(principal.tenantId())
            .orElseThrow(() -> new ResourceNotFoundException("TENANT_NOT_FOUND", "Tenant not found"));
        return new TenantMeResponse(
            tenant.getId(),
            tenant.getSlug(),
            tenant.getName(),
            tenant.getDefaultCurrency(),
            tenant.getDualApprovalThreshold(),
            tenant.getDailyTransferLimit(),
            principal.userId(),
            principal.roles(),
            tenant.getCreatedAt()
        );
    }
}
