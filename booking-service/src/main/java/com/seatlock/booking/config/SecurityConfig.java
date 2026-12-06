package com.seatlock.booking.config;

import com.seatlock.common.security.jwt.JwtService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Stateless JWT security for booking-service: every API call needs a valid access token, because every booking
 * action belongs to a user (and booking forwards that token to catalog-service).
 *
 * <p>The gateway checks the token too, but this service never trusts that alone (CLAUDE.md decision 6): it verifies
 * the JWT itself with the shared secret and ignores {@code X-User-*} headers. Same pattern as auth and catalog.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    @Bean
    // java:S4502 (CSRF disabled) reviewed, safe: the API is stateless (STATELESS below, no session cookie, proven by
    // StatelessSecurityIT) and authenticates only by the Authorization header; no cookie is ever a credential, so a
    // forged cross-site request has nothing to ride on. See docs/progress/P13.md.
    @SuppressWarnings("java:S4502")
    SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JwtService jwtService,
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver exceptionResolver) {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth
                        // Probes and metrics are called by Kubernetes/Prometheus without a user token
                        .requestMatchers("/actuator/health/**", "/actuator/info", "/actuator/prometheus").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        .requestMatchers("/error").permitAll()
                        // WebSocket upgrade: browsers cannot add an Authorization header to it, so the access token is
                        // checked in the STOMP CONNECT frame instead (StompAuthChannelInterceptor)
                        .requestMatchers("/ws").permitAll()
                        // Admin analytics; everything else is per user and checked in the services
                        .requestMatchers("/api/v1/analytics/**").hasRole("ADMIN")
                        .anyRequest().authenticated())
                .addFilterBefore(new JwtAuthenticationFilter(jwtService), UsernamePasswordAuthenticationFilter.class)
                // 401/403 raised inside the filter chain are rendered by GlobalExceptionHandler as ProblemDetail
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, ex) ->
                                exceptionResolver.resolveException(request, response, null, ex))
                        .accessDeniedHandler((request, response, ex) ->
                                exceptionResolver.resolveException(request, response, null, ex)));
        return http.build();
    }
}
