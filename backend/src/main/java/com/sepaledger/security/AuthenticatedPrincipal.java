package com.sepaledger.security;

import java.util.Set;
import java.util.UUID;

public record AuthenticatedPrincipal(
    UUID tenantId,
    String tenantSlug,
    String userId,
    Set<String> roles
) {
}
