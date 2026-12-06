package com.seatlock.catalog.config;

import com.seatlock.common.security.jwt.JwtService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Stateless JWT security for catalog-service, in two layers:
 * <ol>
 *   <li><b>URL rules (here):</b> browsing ({@code GET} on movies, theatres, shows) is public; everything else,
 *       including every write and {@code /internal/**}, needs a valid access token.</li>
 *   <li><b>Method rules:</b> the {@code *AdminController} classes carry {@code @PreAuthorize("hasRole('ADMIN')")}
 *       ({@link EnableMethodSecurity}). So an admin endpoint stays protected even if a URL rule is later loosened by
 *       mistake, and the rule is visible right next to the code it protects.</li>
 * </ol>
 * The gateway checks the token too, but this service never trusts that alone (CLAUDE.md decision 6): it verifies the
 * JWT itself and ignores {@code X-User-*} headers.
 */
@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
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
                        // Anyone may browse the catalog
                        .requestMatchers(HttpMethod.GET,
                                "/api/v1/movies", "/api/v1/movies/**",
                                "/api/v1/theatres", "/api/v1/theatres/**",
                                "/api/v1/shows/**").permitAll()
                        // Probes and metrics are called by Kubernetes/Prometheus without a user token
                        .requestMatchers("/actuator/health/**", "/actuator/info", "/actuator/prometheus").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        .requestMatchers("/error").permitAll()
                        // Writes (admin, checked again per method) and /internal/** (booking-service, which forwards
                        // the user's token)
                        .anyRequest().authenticated())
                .addFilterBefore(new JwtAuthenticationFilter(jwtService), UsernamePasswordAuthenticationFilter.class)
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, ex) ->
                                exceptionResolver.resolveException(request, response, null, ex))
                        .accessDeniedHandler((request, response, ex) ->
                                exceptionResolver.resolveException(request, response, null, ex)));
        return http.build();
    }
}
