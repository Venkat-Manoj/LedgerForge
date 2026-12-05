package dev.venkat.ledgerforge.config;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;

@Component
public class RedisRateLimitFilter extends OncePerRequestFilter {
    private static final DefaultRedisScript<Long> INCREMENT = new DefaultRedisScript<>(
        "local n=redis.call('INCR',KEYS[1]); if n==1 then redis.call('EXPIRE',KEYS[1],ARGV[1]) end; return n", Long.class);
    private final StringRedisTemplate redis;
    public RedisRateLimitFilter(StringRedisTemplate redis) { this.redis = redis; }
    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/v1/");
    }
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) { chain.doFilter(request, response); return; }
        try {
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(auth.getName().getBytes(StandardCharsets.UTF_8)));
            Long count = redis.execute(INCREMENT, List.of("ledgerforge:rate:" + digest), "60");
            if (count == null) { response.sendError(HttpStatus.SERVICE_UNAVAILABLE.value(), "Rate-limit service unavailable."); return; }
            response.setHeader("RateLimit-Limit", "120");
            response.setHeader("RateLimit-Remaining", Integer.toString(Math.max(0, 120 - count.intValue())));
            response.setHeader("RateLimit-Reset", "60");
            if (count > 120) { response.sendError(HttpStatus.TOO_MANY_REQUESTS.value(), "Request rate limit exceeded."); return; }
        } catch (DataAccessException ex) {
            response.sendError(HttpStatus.SERVICE_UNAVAILABLE.value(), "Rate-limit service unavailable."); return;
        } catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
        chain.doFilter(request, response);
    }
}
