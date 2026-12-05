package dev.venkat.ledgerforge.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.filter.OncePerRequestFilter;

class ApiSafetyTest {
    @AfterEach void clearContext() { SecurityContextHolder.clearContext(); }

    @Test void productionRejectsTheLocalDemoPassword() {
        var config = new SecurityConfig(); var encoder = new BCryptPasswordEncoder();
        assertThatThrownBy(() -> config.users(encoder, "demo", "local-demo-change-me", "prod"))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("Production requires");
        var users = config.users(encoder, "service-user", "a-unique-production-password-long-enough", "prod");
        assertThat(users.loadUserByUsername("service-user").getPassword()).isNotEqualTo("a-unique-production-password-long-enough");
        assertThat(encoder.matches("a-unique-production-password-long-enough", users.loadUserByUsername("service-user").getPassword())).isTrue();
    }

    @Test void requestIdFilterRejectsMalformedCallerIdsAndEchoesGeneratedUuid() throws Exception {
        OncePerRequestFilter filter = new RequestIdFilter();
        var request = new MockHttpServletRequest("GET", "/api/v1/accounts");
        request.addHeader("X-Request-ID", "bad\r\nInjected: yes");
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> {});
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(java.util.UUID.fromString(response.getHeader("X-Request-ID"))).isNotNull();
    }

    @Test void redisRateLimitBlocksOverLimitAndFailsClosedWhenRedisIsDown() throws Exception {
        var auth = new UsernamePasswordAuthenticationToken("demo", "ignored", java.util.List.of(new SimpleGrantedAuthority("ROLE_USER")));
        SecurityContextHolder.getContext().setAuthentication(auth);
        var redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(DefaultRedisScript.class), anyList(), anyString())).thenReturn(121L);
        var filter = new RedisRateLimitFilter(redis);
        var request = new MockHttpServletRequest("POST", "/api/v1/transfers");
        var limited = new MockHttpServletResponse();
        filter.doFilter(request, limited, (req, res) -> { throw new AssertionError("over-limit request reached endpoint"); });
        assertThat(limited.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());

        when(redis.execute(any(DefaultRedisScript.class), anyList(), anyString()))
            .thenThrow(new org.springframework.data.redis.RedisSystemException("redis down", new RuntimeException()));
        var unavailable = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("POST", "/api/v1/transfers"), unavailable,
            (req, res) -> { throw new AssertionError("request reached endpoint while limiter unavailable"); });
        assertThat(unavailable.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());
    }
}
