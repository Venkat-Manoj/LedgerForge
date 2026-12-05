package dev.venkat.ledgerforge.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;

@Configuration
public class SecurityConfig {
    @Bean SecurityFilterChain security(HttpSecurity http, RedisRateLimitFilter limiter) throws Exception {
        return http.csrf(csrf -> csrf.disable())
            .authorizeHttpRequests(auth -> auth.requestMatchers("/actuator/health/**", "/actuator/prometheus").permitAll()
                .anyRequest().authenticated())
            .httpBasic(Customizer.withDefaults())
            .addFilterAfter(limiter, BasicAuthenticationFilter.class).build();
    }
    @Bean PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(); }
    @Bean UserDetailsService users(PasswordEncoder encoder,
          @org.springframework.beans.factory.annotation.Value("${LEDGERFORGE_USER:demo}") String username,
          @org.springframework.beans.factory.annotation.Value("${LEDGERFORGE_PASSWORD:local-demo-change-me}") String password,
          @org.springframework.beans.factory.annotation.Value("${spring.profiles.active:local}") String profile) {
        if (profile.contains("prod") && (password.equals("local-demo-change-me") || password.length() < 24))
            throw new IllegalStateException("Production requires a unique LEDGERFORGE_PASSWORD with at least 24 characters");
        if (password.length() < 16 && !password.equals("local-demo-change-me"))
            throw new IllegalStateException("LEDGERFORGE_PASSWORD must contain at least 16 characters");
        return new InMemoryUserDetailsManager(User.withUsername(username).password(encoder.encode(password)).roles("USER").build());
    }
}
