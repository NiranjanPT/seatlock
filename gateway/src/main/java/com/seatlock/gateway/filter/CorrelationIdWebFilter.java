package com.seatlock.gateway.filter;

import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR;

import com.seatlock.common.web.CorrelationIds;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import reactor.util.context.Context;

/**
 * Gives every request a correlation id, first of all filters, so even refusals (401, 404, 429) and errors carry one.
 *
 * <ul>
 *   <li>Keeps the caller's {@code X-Correlation-Id} if it is short and plain ({@code [A-Za-z0-9._-]{1,100}}, the same
 *       rule booking applies), otherwise generates a UUID. A client cannot inject log lines or huge values.</li>
 *   <li>Forwards it to the backend (request header), which logs it and copies it into Kafka events.</li>
 *   <li>Returns it to the client (set once just before the response is committed, replacing the backend's echo).</li>
 *   <li>Stores it in the Reactor Context (logging, see {@link MdcContextPropagation}) and as an exchange attribute
 *       (the error handler).</li>
 *   <li>Writes one access-log line per request: method, path, status, route and time to the response head.</li>
 * </ul>
 *
 * <p>A {@link WebFilter} rather than a Gateway {@code GlobalFilter}: global filters only run for requests that matched
 * a route, and the correlation id is needed for unmatched paths and preflight requests too.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationIdWebFilter implements WebFilter {

    /** Exchange attribute holding the id. */
    public static final String ATTRIBUTE = CorrelationIdWebFilter.class.getName() + ".id";

    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9._-]{1,100}");
    private static final Logger accessLog = LoggerFactory.getLogger("com.seatlock.gateway.access");

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String incoming = exchange.getRequest().getHeaders().getFirst(CorrelationIds.HEADER);
        String id = incoming != null && VALID.matcher(incoming).matches() ? incoming : CorrelationIds.newId();

        ServerHttpRequest request = exchange.getRequest().mutate()
                .headers(headers -> headers.set(CorrelationIds.HEADER, id))
                .build();
        ServerWebExchange withId = exchange.mutate().request(request).build();
        withId.getAttributes().put(ATTRIBUTE, id);

        long start = System.nanoTime();
        withId.getResponse().beforeCommit(() -> {
            withId.getResponse().getHeaders().set(CorrelationIds.HEADER, id);
            logAccess(withId, id, start);
            return Mono.empty();
        });

        return chain.filter(withId).contextWrite(Context.of(CorrelationIds.MDC_KEY, id));
    }

    private static void logAccess(ServerWebExchange exchange, String id, long startNanos) {
        if (!accessLog.isInfoEnabled()) {
            return;
        }
        // Explicit MDC scope: this callback runs on whatever thread commits the response
        MDC.put(CorrelationIds.MDC_KEY, id);
        try {
            HttpStatusCode status = exchange.getResponse().getStatusCode();
            Route route = exchange.getAttribute(GATEWAY_ROUTE_ATTR);
            long millis = (System.nanoTime() - startNanos) / 1_000_000;
            // Path only: query strings can contain personal data (search terms, emails)
            accessLog.info("{} {} → {} route={} {} ms", exchange.getRequest().getMethod(),
                    exchange.getRequest().getPath().value(), status == null ? 200 : status.value(),
                    route == null ? "-" : route.getId(), millis);
        } finally {
            MDC.remove(CorrelationIds.MDC_KEY);
        }
    }
}
