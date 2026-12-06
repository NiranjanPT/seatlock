package com.seatlock.auth.config;

import com.seatlock.common.security.jwt.JwtService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Stateless JWT security for auth-service.
 *
 * <ul>
 *   <li><b>No session, no CSRF tokens:</b> CSRF attacks ride on cookies the browser sends automatically. The API
 *       is authorised by an {@code Authorization} header that a malicious page cannot add. The only cookie is the
 *       browser's refresh cookie ({@code RefreshCookies}), and it is protected without CSRF tokens:
 *       <ul>
 *         <li>{@code SameSite=Strict}: the browser never attaches it to a request started by another site.</li>
 *         <li>{@code Path=/api/v1/auth}: it only reaches login/refresh/logout.</li>
 *         <li>Only the web-mode handlers read it, and they require the custom header {@code X-Auth-Client: web}.
 *             A cross-site form cannot send a custom header, and a cross-site {@code fetch} with one needs a CORS
 *             preflight that the gateway refuses. A request without the header is handled by API mode, which
 *             ignores cookies.</li>
 *         <li>A forged refresh would be useless anyway: the new token comes back in a response the attacker's page
 *             cannot read.</li>
 *       </ul></li>
 *   <li><b>401/403 as ProblemDetail:</b> errors raised inside the filter chain never reach
 *       {@code @RestControllerAdvice} on their own. The entry point and access-denied handler hand them to MVC's
 *       {@link HandlerExceptionResolver}, so they get the same RFC 7807 body as every other error.</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    @Bean
    // java:S4502 (CSRF disabled) reviewed, safe: the API is stateless (STATELESS below, no session cookie, proven by
    // StatelessSecurityIT) and authenticates only by the Authorization header. The one cookie, the refresh cookie, is
    // SameSite=Strict and read only with the custom header X-Auth-Client: web (WebAuthFlowIT.withoutTheHeader-
    // TheCookieIsIgnored). See the class Javadoc and docs/progress/P13.md.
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
                        // Getting a token cannot require a token. Logout is authorised by the refresh token itself.
                        .requestMatchers(HttpMethod.POST,
                                "/api/v1/auth/register", "/api/v1/auth/login",
                                "/api/v1/auth/refresh", "/api/v1/auth/logout").permitAll()
                        // Probes and metrics are called by Kubernetes/Prometheus without a user token
                        .requestMatchers("/actuator/health/**", "/actuator/info", "/actuator/prometheus").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        .requestMatchers("/error").permitAll()
                        .anyRequest().authenticated())
                .addFilterBefore(new JwtAuthenticationFilter(jwtService), UsernamePasswordAuthenticationFilter.class)
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, ex) ->
                                exceptionResolver.resolveException(request, response, null, ex))
                        .accessDeniedHandler((request, response, ex) ->
                                exceptionResolver.resolveException(request, response, null, ex)));
        return http.build();
    }

    /**
     * BCrypt: deliberately slow (cost 10, about 2^10 rounds) and salted per password, so a leaked database is
     * expensive to brute-force. It only uses the first 72 bytes of a password; the request DTOs enforce that limit.
     */
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
