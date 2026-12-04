package com.seatlock.gateway.filter;

import com.seatlock.gateway.error.GatewayProblemException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Applies {@link PathGuard} to every request before routing: {@code /internal/**} → 404 (never reaches a backend,
 * whatever routes exist) and ambiguous paths → 400. Runs right after the correlation id filter.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class PathGuardFilter implements WebFilter {

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        return switch (PathGuard.check(exchange.getRequest().getURI().getRawPath())) {
            case ALLOW -> chain.filter(exchange);
            case NOT_FOUND -> Mono.error(GatewayProblemException.notFound());
            case BAD_REQUEST -> Mono.error(GatewayProblemException.badRequest("Malformed request path"));
        };
    }
}
