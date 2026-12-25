package com.sepaledger.security;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * Extracts tenant and actor identity strictly from the verified JWT in SecurityContextHolder.
 * Spoofed client headers are never trusted.
 */
public final class TenantContext {

    private TenantContext() {
    }

    public static AuthenticatedPrincipal current() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (!(auth instanceof JwtAuthenticationToken jwtAuth)) {
            throw new AccessDeniedException("Missing authenticated JWT context");
        }
        Jwt jwt = jwtAuth.getToken();
        String tenantIdRaw = jwt.getClaimAsString("tenant_id");
        if (tenantIdRaw == null || tenantIdRaw.isBlank()) {
            throw new AccessDeniedException("JWT is missing required tenant_id claim");
        }
        UUID tenantId;
        try {
            tenantId = UUID.fromString(tenantIdRaw);
        } catch (IllegalArgumentException ex) {
            throw new AccessDeniedException("Invalid tenant_id claim format");
        }

        String tenantSlug = jwt.getClaimAsString("tenant_slug");
        String userId = jwt.getSubject();
        if (userId == null || userId.isBlank()) {
            throw new AccessDeniedException("JWT is missing required sub claim");
        }

        Set<String> roles = new LinkedHashSet<>();
        for (GrantedAuthority authority : jwtAuth.getAuthorities()) {
            String value = authority.getAuthority();
            if (value != null && value.startsWith("ROLE_")) {
                roles.add(value.substring("ROLE_".length()));
            }
        }

        MDC.put("tenantId", tenantId.toString());
        MDC.put("userId", userId);
        return new AuthenticatedPrincipal(tenantId, tenantSlug == null ? "" : tenantSlug, userId, roles);
    }

    public static Set<String> extractRawRoles(Jwt jwt) {
        Set<String> roles = new LinkedHashSet<>();
        Object directRoles = jwt.getClaim("roles");
        if (directRoles instanceof Collection<?> collection) {
            for (Object item : collection) {
                if (item != null) {
                    roles.add(item.toString());
                }
            }
        }
        Object realmAccess = jwt.getClaim("realm_access");
        if (realmAccess instanceof Map<?, ?> map && map.get("roles") instanceof Collection<?> realmRoles) {
            for (Object item : realmRoles) {
                if (item != null) {
                    roles.add(item.toString());
                }
            }
        }
        return roles;
    }
}
