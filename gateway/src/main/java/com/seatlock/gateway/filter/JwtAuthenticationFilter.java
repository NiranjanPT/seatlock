package com.seatlock.gateway.filter;

import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR;

import com.seatlock.common.security.jwt.AccessTokenClaims;
import com.seatlock.common.security.jwt.InvalidTokenException;
import com.seatlock.common.security.jwt.JwtService;
import com.seatlock.gateway.config.Routes.Access;
import com.seatlock.gateway.error.GatewayProblemException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Validates the access token at the edge and passes a trusted identity on.
 *
 * <ol>
 *   <li>Reads {@code Authorization: Bearer <jwt>} and verifies it with {@code common}'s {@link JwtService} (HS256
 *       signature, issuer, expiry): the same code and secret as every service.</li>
 *   <li>Decides from the matched route's {@link Access} rule whether a token is required. Missing or invalid there →
 *       401 ProblemDetail, and the backend is never called.</li>
 *   <li>Strips client-sent {@code X-User-*} headers and, for a valid token, adds {@code X-User-Id}/{@code X-User-Roles}.</li>
 *   <li>Forwards {@code Authorization} unchanged: each service re-validates the token itself (defence in depth, decision
 *       6), so a request that bypasses the gateway (a misconfigured network policy, a compromised pod) gains nothing.</li>
 * </ol>
 *
 * <p>On public routes a bad token is not an error at the gateway: the request continues as anonymous (no
 * {@code X-User-*}), the header is still forwarded and the service decides. Browsing must not break because a stale
 * token is still in the browser.
 *
 * <p>Runs after route matching (it is a GlobalFilter) and the metrics filter, and before the rate limiter, which uses the verified user id as
 * its key. Hence floods of invalid tokens on protected routes are answered with 401 before rate limiting: HMAC
 * verification is cheap, and volumetric attacks belong to a WAF / ingress limit in front.
 */
@Component
public class JwtAuthenticationFilter implements GlobalFilter, Ordered {

    /** After the body size check, before the rate limiter. See {@link FilterOrders}. */
    public static final int ORDER = FilterOrders.JWT;

    /** Exchange attribute holding the verified {@link AccessTokenClaims}, if any. */
    public static final String CLAIMS_ATTRIBUTE = JwtAuthenticationFilter.class.getName() + ".claims";

    private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationFilter.class);
    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtService jwtService;

    public JwtAuthenticationFilter(JwtService jwtService) {
        this.jwtService = jwtService;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        Route route = exchange.getAttribute(GATEWAY_ROUTE_ATTR);
        boolean tokenRequired = Access.of(route).requiresToken(request.getMethod());

        String authorization = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        AccessTokenClaims claims = null;
        String rejection = null;
        if (authorization == null || authorization.isBlank()) {
            rejection = "Missing bearer token";
        } else if (!authorization.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            rejection = "Authorization header is not a bearer token";
        } else {
            try {
                claims = jwtService.parseAccessToken(authorization.substring(BEARER_PREFIX.length()).strip());
            } catch (InvalidTokenException e) {
                // The reason (expired, bad signature, ...) is logged for us, not sent to the client
                log.debug("Rejected token on {} {}: {}", request.getMethod(), request.getPath(), e.getMessage());
                rejection = "Invalid or expired access token";
            }
        }

        if (tokenRequired && claims == null) {
            return Mono.error(GatewayProblemException.unauthorized(rejection, authorization != null));
        }

        AccessTokenClaims verified = claims;
        ServerHttpRequest forwarded = request.mutate()
                .headers(headers -> UserHeaders.replace(headers, verified))
                .build();
        if (verified != null) {
            exchange.getAttributes().put(CLAIMS_ATTRIBUTE, verified);
        }
        return chain.filter(exchange.mutate().request(forwarded).build());
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
