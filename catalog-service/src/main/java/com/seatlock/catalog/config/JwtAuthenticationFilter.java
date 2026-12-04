package com.seatlock.catalog.config;

import com.seatlock.common.security.jwt.AccessTokenClaims;
import com.seatlock.common.security.jwt.InvalidTokenException;
import com.seatlock.common.security.jwt.JwtService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates a request from its {@code Authorization: Bearer <jwt>} header, verified with common's
 * {@link JwtService}, the same code the gateway uses (defence in depth, CLAUDE.md decision 6).
 *
 * <p>This filter never rejects a request itself. With no token or a bad token it leaves the request anonymous:
 * public endpoints still work, and protected ones are answered with 401 by the security chain's entry point.
 *
 * <p>Deliberately not a {@code @Component}: Spring Boot would also register any Filter bean with the servlet
 * container, outside the security chain. It is created in {@link SecurityConfig} instead.
 */
class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationFilter.class);
    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtService jwtService;

    JwtAuthenticationFilter(JwtService jwtService) {
        this.jwtService = jwtService;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null && header.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            String token = header.substring(BEARER_PREFIX.length()).trim();
            try {
                AccessTokenClaims claims = jwtService.parseAccessToken(token);
                AuthenticatedUser principal =
                        new AuthenticatedUser(claims.userId(), claims.email(), claims.name(), claims.role());
                UsernamePasswordAuthenticationToken authentication = UsernamePasswordAuthenticationToken.authenticated(
                        principal, null, List.of(new SimpleGrantedAuthority(claims.role().authority())));

                SecurityContext context = SecurityContextHolder.createEmptyContext();
                context.setAuthentication(authentication);
                SecurityContextHolder.setContext(context);
            } catch (InvalidTokenException e) {
                // The reason is useful for debugging but is never sent to the client
                log.debug("Rejected access token: {}", e.getMessage());
                SecurityContextHolder.clearContext();
            }
        }
        chain.doFilter(request, response);
    }
}
