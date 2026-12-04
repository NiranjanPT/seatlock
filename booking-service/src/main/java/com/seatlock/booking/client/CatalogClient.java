package com.seatlock.booking.client;

import com.seatlock.booking.config.CacheConfig;
import com.seatlock.booking.config.CatalogProperties;
import com.seatlock.booking.service.ResourceNotFoundException;
import com.seatlock.common.catalog.ShowSeatingInfo;
import com.seatlock.common.web.CorrelationIds;
import java.net.http.HttpClient;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Reads a show's seats and prices from catalog-service's internal endpoint {@code GET /internal/v1/shows/{id}}
 * (CLAUDE.md decision 4).
 *
 * <ul>
 *   <li><b>Direct, not through the gateway:</b> service-to-service traffic stays inside the cluster, and the gateway
 *       never routes {@code /internal/**}.</li>
 *   <li><b>Token relay:</b> catalog re-validates JWTs too (decision 6), so the caller's {@code Authorization} header is
 *       forwarded. No service account or shared API key is needed.</li>
 *   <li><b>Correlation id:</b> the current request's id (from the MDC) is sent as {@code X-Correlation-Id}, so
 *       catalog's log lines for this call carry the same id as the gateway's and booking's.</li>
 *   <li><b>Timeouts:</b> without them a slow catalog would tie up a booking thread per request until the whole service
 *       stalls. Failures become {@link CatalogUnavailableException} (503).</li>
 *   <li><b>Cache:</b> a show's seats never change and its prices rarely do, so results are kept in a local Caffeine
 *       cache for a short time ({@code spring.cache.caffeine.spec}). {@code sync = true} means concurrent misses for
 *       one show make a single call while the others wait for its result: 100 simultaneous first requests cost one
 *       catalog call, not 100. Exceptions are never cached.</li>
 * </ul>
 */
@Component
public class CatalogClient {

    private static final Logger log = LoggerFactory.getLogger(CatalogClient.class);

    private final RestClient restClient;

    public CatalogClient(RestClient.Builder builder, CatalogProperties properties) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                // Plain HTTP/1.1: the JDK client would otherwise try an HTTP/2 upgrade on every cleartext connection
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(properties.readTimeout());

        this.restClient = builder.clone()
                .baseUrl(properties.baseUrl())
                .requestFactory(requestFactory)
                .requestInterceptor(relayAuthorizationHeader())
                .requestInterceptor(propagateCorrelationId())
                .build();
    }

    /**
     * @throws ResourceNotFoundException  catalog does not know the show (404)
     * @throws CatalogUnavailableException catalog failed, timed out or could not be reached
     */
    @Cacheable(cacheNames = CacheConfig.SHOW_SEATING, key = "#showId", sync = true)
    public ShowSeatingInfo getSeating(UUID showId) {
        try {
            return restClient.get()
                    .uri("/internal/v1/shows/{id}", showId)
                    .retrieve()
                    .onStatus(status -> status.value() == HttpStatus.NOT_FOUND.value(), (request, response) -> {
                        throw new ResourceNotFoundException("Show " + showId + " does not exist");
                    })
                    .body(ShowSeatingInfo.class);
        } catch (RestClientException e) {
            // 5xx, 401/403 (a misconfigured secret), timeouts, refused connections, unreadable bodies
            log.warn("catalog-service call for show {} failed: {}", showId, e.getMessage());
            throw new CatalogUnavailableException("The show catalog is temporarily unavailable", e);
        }
    }

    /** Sends the current correlation id (set by {@code CorrelationIdFilter}) on the outgoing call, if there is one. */
    private static ClientHttpRequestInterceptor propagateCorrelationId() {
        return (request, body, execution) -> {
            String correlationId = MDC.get(CorrelationIds.MDC_KEY);
            if (correlationId != null) {
                request.getHeaders().set(CorrelationIds.HEADER, correlationId);
            }
            return execution.execute(request, body);
        };
    }

    /** Copies the incoming request's {@code Authorization} header onto the outgoing call, if there is one. */
    private static ClientHttpRequestInterceptor relayAuthorizationHeader() {
        return (request, body, execution) -> {
            if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
                String authorization = attributes.getRequest().getHeader(HttpHeaders.AUTHORIZATION);
                if (authorization != null) {
                    request.getHeaders().set(HttpHeaders.AUTHORIZATION, authorization);
                }
            }
            return execution.execute(request, body);
        };
    }
}
