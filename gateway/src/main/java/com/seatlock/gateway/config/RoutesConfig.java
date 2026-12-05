package com.seatlock.gateway.config;

import static com.seatlock.gateway.config.Routes.ACCESS_METADATA;

import com.seatlock.gateway.config.Routes.Access;
import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.GatewayFilterSpec;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The route table. Written with the Java DSL (rather than YAML) so the ids, orders and access rules are constants
 * that the filters and tests share, and a typo fails compilation instead of silently opening a path.
 *
 * <p>What is deliberately <b>not</b> here: {@code /internal/**}. Catalog's internal API is for booking only, called
 * directly inside the cluster (CLAUDE.md decision 4). No route matches it, and {@code PathGuardFilter} rejects it before
 * route lookup, so even a future catch-all route could not expose it.
 *
 * <p>Every route gets SCG's {@code SecureHeaders} filter ({@link #commonFilters}). SCG's {@code default-filters}
 * property only applies to routes defined in properties, not to Java DSL routes, hence the explicit call.
 *
 * <p>Paths keep their {@code /api/v1} prefix: the services serve the same paths, so no rewriting is needed and a URL
 * means the same thing at the gateway and at the service.
 *
 * <p>API docs: {@code /api-docs/auth|catalog|booking} are the services' OpenAPI documents ({@code /v3/api-docs} there),
 * which the gateway's Swagger UI ({@code /swagger-ui.html}) lists. They exist only while
 * {@code springdoc.api-docs.enabled} is true ({@code SPRINGDOC_ENABLED=false} on AWS removes them and the UI). They are
 * not under {@code /v3/api-docs/...}: springdoc's own {@code /v3/api-docs/{group}} handler on the gateway would answer
 * before any route is looked up.
 */
@Configuration(proxyBeanMethods = false)
public class RoutesConfig {

    @Bean
    RouteLocator seatlockRoutes(RouteLocatorBuilder builder, GatewayProperties properties,
            @Value("${springdoc.api-docs.enabled:true}") boolean apiDocsEnabled) {
        GatewayProperties.Routes urls = properties.routes();
        RouteLocatorBuilder.Builder routes = builder.routes()
                // WebSocket upgrade (STOMP). SCG's WebsocketRoutingFilter switches http:// to ws:// when the request
                // is an upgrade, so the same booking URL works. No gateway token check: browsers cannot send headers
                // on the handshake; booking validates the JWT in the STOMP CONNECT frame (and the Origin header).
                .route(Routes.BOOKING_WS, r -> r.order(Routes.ORDER_WEBSOCKET)
                        .path("/ws/**")
                        .filters(RoutesConfig::commonFilters)
                        .metadata(ACCESS_METADATA, Access.HANDSHAKE.name())
                        .uri(urls.bookingServiceUrl()))
                // Booking's endpoints nested under a show. Checked before catalog's /api/v1/shows/** (decision 1).
                .route(Routes.BOOKING_SHOW_HOLDS, r -> r.order(Routes.ORDER_BOOKING_SHOW_PATHS)
                        .path("/api/v1/shows/*/holds/**")
                        .filters(RoutesConfig::commonFilters)
                        .uri(urls.bookingServiceUrl()))
                .route(Routes.BOOKING_SHOW_SEATS, r -> r.order(Routes.ORDER_BOOKING_SHOW_PATHS)
                        .path("/api/v1/shows/*/seats/**")
                        .filters(RoutesConfig::commonFilters)
                        .uri(urls.bookingServiceUrl()))
                // Checkout, booking history and cancel; admin analytics (booking enforces ADMIN itself)
                .route(Routes.BOOKING, r -> r.order(Routes.ORDER_BOOKING)
                        .path("/api/v1/bookings/**", "/api/v1/analytics/**")
                        .filters(RoutesConfig::commonFilters)
                        .uri(urls.bookingServiceUrl()))
                // Getting a token cannot require a token; logout is authorised by the refresh token in its body.
                .route(Routes.AUTH, r -> r.order(Routes.ORDER_AUTH)
                        .path("/api/v1/auth/**")
                        .filters(RoutesConfig::commonFilters)
                        .metadata(ACCESS_METADATA, Access.PUBLIC.name())
                        .uri(urls.authServiceUrl()))
                .route(Routes.AUTH_USERS, r -> r.order(Routes.ORDER_AUTH)
                        .path("/api/v1/users/**")
                        .filters(RoutesConfig::commonFilters)
                        .uri(urls.authServiceUrl()))
                // Catalog's admin-only reads (overview counts, the show list): a token is needed even for GET, so an
                // anonymous caller is refused here, not only by catalog (decision 6). Catalog checks the ADMIN role.
                .route(Routes.CATALOG_ADMIN, r -> r.order(Routes.ORDER_CATALOG)
                        .path("/api/v1/admin/**")
                        .filters(RoutesConfig::commonFilters)
                        .uri(urls.catalogServiceUrl()))
                // Catalog: public reads (incl. the poster redirect /api/v1/movies/{id}/poster), admin writes.
                // Last, because /api/v1/shows/** would otherwise swallow booking's seats/holds paths.
                .route(Routes.CATALOG, r -> r.order(Routes.ORDER_CATALOG)
                        .path("/api/v1/movies/**", "/api/v1/theatres/**", "/api/v1/shows/**")
                        .filters(RoutesConfig::commonFilters)
                        .metadata(ACCESS_METADATA, Access.PUBLIC_READS.name())
                        .uri(urls.catalogServiceUrl()));
        if (apiDocsEnabled) {
            apiDocs(routes, Routes.AUTH_DOCS, "/api-docs/auth", urls.authServiceUrl());
            apiDocs(routes, Routes.CATALOG_DOCS, "/api-docs/catalog", urls.catalogServiceUrl());
            apiDocs(routes, Routes.BOOKING_DOCS, "/api-docs/booking", urls.bookingServiceUrl());
        }
        return routes.build();
    }

    /** {@code path} → the service's {@code /v3/api-docs}, public (documentation describes the API, it is not data). */
    private static void apiDocs(RouteLocatorBuilder.Builder routes, String id, String path, URI serviceUrl) {
        routes.route(id, r -> r.order(Routes.ORDER_API_DOCS)
                .path(path)
                .filters(filters -> commonFilters(filters).setPath("/v3/api-docs"))
                .metadata(ACCESS_METADATA, Access.PUBLIC.name())
                .uri(serviceUrl));
    }

    /**
     * Filters for every route. {@code SecureHeaders} adds X-Content-Type-Options: nosniff, X-Frame-Options: DENY,
     * Referrer-Policy, Content-Security-Policy and friends; which ones (HSTS is off locally) is configured under
     * {@code spring.cloud.gateway.server.webflux.filter.secure-headers}.
     */
    private static GatewayFilterSpec commonFilters(GatewayFilterSpec filters) {
        return filters.secureHeaders();
    }
}
