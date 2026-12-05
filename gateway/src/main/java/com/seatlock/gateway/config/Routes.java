package com.seatlock.gateway.config;

import org.springframework.cloud.gateway.route.Route;
import org.springframework.http.HttpMethod;

/**
 * Route ids, orders and the access metadata that {@link RoutesConfig} sets and the filters read.
 *
 * <p><b>Why access rules hang off the route:</b> the gateway decides "is a token needed?" from the route that actually
 * serves the request, not from a separate list of path prefixes. {@code GET /api/v1/shows/{id}/seats} matches the
 * booking seats route (protected) before catalog's public {@code /api/v1/shows/**}, so the ordering that sends it to
 * booking also makes it need a token. One decision, no way for the two lists to drift apart.
 */
public final class Routes {

    // Route ids: they also appear as routeId tags in the spring_cloud_gateway_requests metric
    public static final String BOOKING_WS = "booking-ws";
    public static final String BOOKING_SHOW_HOLDS = "booking-show-holds";
    public static final String BOOKING_SHOW_SEATS = "booking-show-seats";
    public static final String BOOKING = "booking";
    public static final String AUTH = "auth";
    public static final String AUTH_USERS = "auth-users";
    public static final String CATALOG = "catalog";
    public static final String CATALOG_ADMIN = "catalog-admin";
    public static final String AUTH_DOCS = "auth-docs";
    public static final String CATALOG_DOCS = "catalog-docs";
    public static final String BOOKING_DOCS = "booking-docs";

    /**
     * Route orders: lower wins. Booking's nested {@code /api/v1/shows/*}{@code /holds|seats} must be checked before
     * catalog's {@code /api/v1/shows/**} (CLAUDE.md decision 1), so catalog, the catch-all for shows, comes last.
     */
    public static final int ORDER_WEBSOCKET = 0;
    public static final int ORDER_BOOKING_SHOW_PATHS = 10;
    public static final int ORDER_BOOKING = 20;
    public static final int ORDER_AUTH = 30;
    public static final int ORDER_CATALOG = 100;
    public static final int ORDER_API_DOCS = 200;

    /** Route metadata key holding the {@link Access} name. */
    public static final String ACCESS_METADATA = "seatlock-access";

    private Routes() {
    }

    /** Who may call a route without a valid access token. */
    public enum Access {
        /** Everything needs a token (the default for a route without metadata). */
        AUTHENTICATED,
        /** Anyone: register, login, refresh, logout (auth-service authorises logout with the refresh token). */
        PUBLIC,
        /** GET/HEAD are public (browsing movies, shows, posters); writes need a token (admin CRUD). */
        PUBLIC_READS,
        /**
         * The gateway does not check: the WebSocket handshake. Browsers cannot add an Authorization header to it, so
         * booking authenticates at STOMP CONNECT instead.
         */
        HANDSHAKE;

        /** Reads a route's access rule; missing or unknown metadata means the safe default, {@link #AUTHENTICATED}. */
        public static Access of(Route route) {
            if (route == null) {
                return AUTHENTICATED;
            }
            Object value = route.getMetadata().get(ACCESS_METADATA);
            if (value == null) {
                return AUTHENTICATED;
            }
            try {
                return valueOf(value.toString());
            } catch (IllegalArgumentException unknown) {
                return AUTHENTICATED;
            }
        }

        /** Whether a request with this method needs a valid token on a route with this rule. */
        public boolean requiresToken(HttpMethod method) {
            return switch (this) {
                case PUBLIC, HANDSHAKE -> false;
                case PUBLIC_READS -> !(HttpMethod.GET.equals(method) || HttpMethod.HEAD.equals(method));
                case AUTHENTICATED -> true;
            };
        }
    }
}
