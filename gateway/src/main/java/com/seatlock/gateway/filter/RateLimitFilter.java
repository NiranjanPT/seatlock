package com.seatlock.gateway.filter;

import com.seatlock.common.security.jwt.AccessTokenClaims;
import com.seatlock.gateway.error.GatewayProblemException;
import com.seatlock.gateway.ratelimit.ClientAddressResolver;
import com.seatlock.gateway.ratelimit.RateLimitPolicy;
import com.seatlock.gateway.ratelimit.RateLimiters;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Charges every routed request to a Redis token bucket and refuses it with 429 when the bucket is empty.
 *
 * <p>SCG's built-in {@code RequestRateLimiter} filter does the same check but answers with an empty 429. Calling the
 * same {@code RedisRateLimiter} from this filter keeps the battle-tested Lua script and lets the refusal be a
 * ProblemDetail with {@code Retry-After}, like every other error. The {@code X-RateLimit-*} headers from the limiter
 * are passed through, so well-behaved clients can slow down before they hit the limit.
 *
 * <p>Key: the verified user id when the request carries a valid token, otherwise the client IP; login and register are
 * always charged to the client IP (see {@link RateLimitPolicy#key} and {@link ClientAddressResolver}). Policy: {@link RateLimitPolicy#forRequest}.
 */
@Component
public class RateLimitFilter implements GlobalFilter, Ordered {

    /** After JWT validation (the user id is known), before routing. See {@link FilterOrders}. */
    public static final int ORDER = FilterOrders.RATE_LIMIT;

    private final RateLimiters rateLimiters;
    private final ClientAddressResolver addresses;

    public RateLimitFilter(RateLimiters rateLimiters, ClientAddressResolver addresses) {
        this.rateLimiters = rateLimiters;
        this.addresses = addresses;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        RateLimitPolicy policy = RateLimitPolicy.forRequest(request.getMethod(), request.getPath().value());
        AccessTokenClaims claims = exchange.getAttribute(JwtAuthenticationFilter.CLAIMS_ATTRIBUTE);
        String key = policy.key(claims == null ? null : claims.userId().toString(), addresses.clientIp(exchange));

        return rateLimiters.isAllowed(policy, key).flatMap(response -> {
            HttpHeaders responseHeaders = exchange.getResponse().getHeaders();
            response.getHeaders().forEach(responseHeaders::set);
            if (response.isAllowed()) {
                return chain.filter(exchange);
            }
            return Mono.error(GatewayProblemException.tooManyRequests(
                    rateLimiters.bucket(policy).retryAfterSeconds()));
        });
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
