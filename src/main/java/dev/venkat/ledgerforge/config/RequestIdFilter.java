package dev.venkat.ledgerforge.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class RequestIdFilter extends OncePerRequestFilter {
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String requestId = validUuid(request.getHeader("X-Request-ID"));
        if (requestId == null) requestId = UUID.randomUUID().toString();
        response.setHeader("X-Request-ID", requestId);
        MDC.put("requestId", requestId);
        try { chain.doFilter(request, response); }
        finally { MDC.remove("requestId"); }
    }
    private String validUuid(String value) {
        if (value == null || value.length() > 36) return null;
        try { return UUID.fromString(value).toString(); }
        catch (IllegalArgumentException ex) { return null; }
    }
}
