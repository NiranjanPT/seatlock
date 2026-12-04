package com.seatlock.gateway.filter;

/**
 * Where SeatLock's global filters sit among Spring Cloud Gateway's own (lower runs first).
 *
 * <pre>
 *   -1     NettyWriteResponseFilter      (SCG: writes the backend response back)
 *    0     GatewayMetricsFilter          (SCG: spring_cloud_gateway_requests_seconds{routeId, status})
 *    0     SecureHeaders route filter    (SCG: nosniff, X-Frame-Options, ...)
 *  100     RequestSizeFilter             413
 *  200     JwtAuthenticationFilter       401, X-User-* headers
 *  300     RateLimitFilter               429
 * 10000    RouteToRequestUrlFilter       (SCG: resolves the backend URL), then the Netty/WebSocket routing filters
 * </pre>
 *
 * <p>Why after the metrics filter: a refusal ends the chain. Placed before {@code GatewayMetricsFilter}, every 401,
 * 413 and 429 would be invisible in the per-route metric, the very numbers an alert on brute force or abuse needs.
 * Placed after it, refusals are timed and tagged like any other response ({@code routeId}, {@code httpStatusCode}).
 *
 * <p>SCG's SecureHeaders filter adds its headers only when the rest of the chain completes successfully, so the
 * gateway's own small {@code problem+json} refusals do not carry them; every response from a backend does.
 */
public final class FilterOrders {

    public static final int REQUEST_SIZE = 100;
    public static final int JWT = 200;
    public static final int RATE_LIMIT = 300;

    private FilterOrders() {
    }
}
