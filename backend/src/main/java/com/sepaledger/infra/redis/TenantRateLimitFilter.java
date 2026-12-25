package com.sepaledger.infra.redis;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Enforces a per-tenant fixed-minute request rate limit using Redis INCR + EXPIRE.
 * Intentionally registered explicitly inside {@code SecurityConfig} (not as a bare servlet component).
 */
public class TenantRateLimitFilter extends OncePerRequestFilter {

    private static final String HEADER_LIMIT = "X-RateLimit-Limit";
    private static final String HEADER_REMAINING = "X-RateLimit-Remaining";

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final boolean enabled;
    private final int requestsPerMinute;

    public TenantRateLimitFilter(
        StringRedisTemplate redisTemplate,
        ObjectMapper objectMapper,
        boolean enabled,
        int requestsPerMinute
    ) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.enabled = enabled;
        this.requestsPerMinute = requestsPerMinute;
    }

    @Override
    protected void doFilterInternal(
        HttpServletRequest request,
        HttpServletResponse response,
        FilterChain filterChain
    ) throws ServletException, IOException {
        if (!enabled || !request.getRequestURI().startsWith("/api/v1/")) {
            filterChain.doFilter(request, response);
            return;
        }

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (!(auth instanceof JwtAuthenticationToken jwtAuth)) {
            filterChain.doFilter(request, response);
            return;
        }

        String tenantId = jwtAuth.getToken().getClaimAsString("tenant_id");
        if (tenantId == null || tenantId.isBlank()) {
            filterChain.doFilter(request, response);
            return;
        }

        long epochMinute = Instant.now().getEpochSecond() / 60;
        String key = "ratelimit:" + tenantId + ":" + epochMinute;
        Long count = redisTemplate.opsForValue().increment(key);
        if (count != null && count == 1L) {
            redisTemplate.expire(key, Duration.ofSeconds(65));
        }

        long currentCount = count == null ? 0L : count;
        long remaining = Math.max(0L, requestsPerMinute - currentCount);
        response.setHeader(HEADER_LIMIT, String.valueOf(requestsPerMinute));
        response.setHeader(HEADER_REMAINING, String.valueOf(remaining));

        if (currentCount > requestsPerMinute) {
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            Map<String, Object> problem = new LinkedHashMap<>();
            problem.put("type", URI.create("https://sepa-ledger.local/errors/rate_limit_exceeded").toString());
            problem.put("title", "Too Many Requests");
            problem.put("status", HttpStatus.TOO_MANY_REQUESTS.value());
            problem.put("detail", "Tenant rate limit exceeded (" + requestsPerMinute + " req/min)");
            problem.put("code", "RATE_LIMIT_EXCEEDED");
            problem.put("timestamp", Instant.now().toString());
            problem.put("path", request.getRequestURI());
            objectMapper.writeValue(response.getWriter(), problem);
            return;
        }

        filterChain.doFilter(request, response);
    }
}
