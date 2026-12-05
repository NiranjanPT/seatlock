package com.seatlock.gateway.error;

import com.seatlock.common.error.ProblemTypes;
import com.seatlock.common.web.CorrelationIds;
import com.seatlock.gateway.filter.CorrelationIdWebFilter;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.webflux.error.ErrorWebExceptionHandler;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.SecureHeadersGatewayFilterFactory;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.codec.HttpMessageWriter;
import org.springframework.http.codec.ServerCodecConfigurer;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponse;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.reactive.result.view.ViewResolver;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.PrematureCloseException;

/**
 * Turns every error that reaches the gateway's edge into an RFC 7807 {@code application/problem+json} response with a
 * {@code urn:seatlock:problem:*} type and the request's {@code correlationId}: the same shape the services use, so the
 * frontend has one error format whether the gateway or a service answered. Never a stack trace or an exception message
 * from inside the gateway.
 *
 * <p>Ordered before Spring Boot's {@code DefaultErrorWebExceptionHandler} ({@code @Order(-1)}), which would render its
 * own JSON (and the HTML whitelabel page for browsers).
 *
 * <ul>
 *   <li>{@link GatewayProblemException}: the gateway's own refusals (401, 404, 400, 413, 429)</li>
 *   <li>Backend unreachable (connection refused, unknown host, connect timeout, connection closed before an answer)
 *       → 503 {@code service-unavailable}</li>
 *   <li>Backend too slow: SCG's response timeout is already a 504 {@code ResponseStatusException}
 *       → 504 {@code gateway-timeout}</li>
 *   <li>Other framework errors ({@link ErrorResponse}, e.g. 404 when no route matches) → their status</li>
 *   <li>Anything else → 500 {@code internal-error}, logged with its stack trace</li>
 * </ul>
 *
 * <p><b>Security headers on errors too:</b> SCG's {@code SecureHeaders} route filter adds them only after the filter
 * chain completes successfully ({@code chain.filter(...).then(add headers)}), so a refusal (an error signal) skipped it.
 * This handler applies the same filter, from the same bean and properties (HSTS still off locally), to every error
 * response it writes: nosniff, X-Frame-Options DENY, CSP, ... are on every response the gateway sends.
 */
@Component
@Order(-2)
public class ProblemDetailErrorHandler implements ErrorWebExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ProblemDetailErrorHandler.class);

    private final ServerResponse.Context responseContext;
    private final GatewayFilter secureHeaders;

    public ProblemDetailErrorHandler(ServerCodecConfigurer codecs, SecureHeadersGatewayFilterFactory secureHeaders) {
        this.secureHeaders = secureHeaders.apply(new SecureHeadersGatewayFilterFactory.Config());
        // The application's own JSON codecs, so ProblemDetail is written exactly as WebFlux controllers would write it
        List<HttpMessageWriter<?>> writers = codecs.getWriters();
        this.responseContext = new ServerResponse.Context() {
            @Override
            public List<HttpMessageWriter<?>> messageWriters() {
                return writers;
            }

            @Override
            public List<ViewResolver> viewResolvers() {
                return List.of();
            }
        };
    }

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable error) {
        if (exchange.getResponse().isCommitted()) {
            // Part of the response is already on the wire (e.g. a backend died mid-body); nothing sane can be added
            return Mono.error(error);
        }
        String correlationId = exchange.getAttribute(CorrelationIdWebFilter.ATTRIBUTE);
        Problem problem = toProblem(error);
        logError(exchange, error, problem, correlationId);

        ProblemDetail body = ProblemDetail.forStatusAndDetail(problem.status(), problem.detail());
        body.setType(ProblemTypes.of(problem.slug()));
        body.setTitle(problem.title());
        body.setInstance(URI.create(exchange.getRequest().getPath().value()));
        if (correlationId != null) {
            body.setProperty(CorrelationIds.PROBLEM_PROPERTY, correlationId);
        }
        // The filter adds its headers once the (here empty) chain completes, before the problem is written
        return secureHeaders.filter(exchange, ignored -> Mono.empty())
                .then(ServerResponse.status(problem.status())
                        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                        .headers(headers -> problem.headers().forEach(headers::set))
                        .bodyValue(body))
                .flatMap(response -> response.writeTo(exchange, responseContext));
    }

    /** What the client is told: status, type slug, title and a detail that never contains internal information. */
    private record Problem(HttpStatusCode status, String slug, String title, String detail,
                           Map<String, String> headers) {
    }

    private static Problem toProblem(Throwable error) {
        if (error instanceof GatewayProblemException refusal) {
            return new Problem(refusal.status(), refusal.slug(), refusal.title(), refusal.getMessage(),
                    refusal.headers());
        }
        if (isBackendUnreachable(error)) {
            return new Problem(HttpStatus.SERVICE_UNAVAILABLE, "service-unavailable", "Service Unavailable",
                    "The service is temporarily unavailable; please try again", Map.of("Retry-After", "5"));
        }
        if (error instanceof ErrorResponse response) {
            HttpStatusCode status = response.getStatusCode();
            if (status.value() == HttpStatus.GATEWAY_TIMEOUT.value()) {
                return new Problem(status, "gateway-timeout", "Gateway Timeout",
                        "The service did not answer in time; please try again", Map.of());
            }
            if (status.is5xxServerError()) {
                return internalError();
            }
            // Framework messages can mention internals (class names, handler details): use a fixed text per status.
            // The type follows the rule every service uses for its framework errors too (ProblemTypes.slugForStatus).
            HttpStatus known = HttpStatus.resolve(status.value());
            String title = known != null ? known.getReasonPhrase() : "Error";
            String slug = ProblemTypes.slugForStatus(status.value(), title);
            String detail = status.value() == 404 ? "No API resource at this path" : title;
            return new Problem(status, slug, title, detail, Map.of());
        }
        return internalError();
    }

    private static Problem internalError() {
        return new Problem(HttpStatus.INTERNAL_SERVER_ERROR, "internal-error", "Internal Server Error",
                "Unexpected error; quote the correlation id when reporting it", Map.of());
    }

    /** Walks the cause chain: Netty and SCG wrap the original connection error. */
    private static boolean isBackendUnreachable(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            // ConnectException also covers Netty's ConnectTimeoutException and "connection refused"
            if (t instanceof ConnectException || t instanceof UnknownHostException
                    || t instanceof PrematureCloseException) {
                return true;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return false;
    }

    private static void logError(ServerWebExchange exchange, Throwable error, Problem problem, String correlationId) {
        // Set explicitly: this runs outside the filter chain whose Reactor Context carries the id
        if (correlationId != null) {
            MDC.put(CorrelationIds.MDC_KEY, correlationId);
        }
        try {
            String request = exchange.getRequest().getMethod() + " " + exchange.getRequest().getPath().value();
            int status = problem.status().value();
            if (status == 500) {
                log.error("Unexpected error for {}", request, error);
            } else if (status >= 500) {
                log.warn("{} → {} {}: {}", request, status, problem.slug(), error.toString());
            } else {
                log.debug("{} → {} {}: {}", request, status, problem.slug(), error.getMessage());
            }
        } finally {
            if (correlationId != null) {
                MDC.remove(CorrelationIds.MDC_KEY);
            }
        }
    }
}
