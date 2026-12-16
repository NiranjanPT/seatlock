package com.seatlock.gateway.ratelimit;

import java.util.List;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * Which token bucket a request is charged to. Each policy has its own numbers ({@code seatlock.gateway.rate-limit.*})
 * and its own Redis keys, so hammering login cannot use up a user's browsing budget, and vice versa.
 */
public enum RateLimitPolicy {

    /** Everything else: browsing, history, the WebSocket handshake. */
    DEFAULT("default"),

    /** POST login/register: strict and always per client IP, even with a valid token (brute-force protection). */
    AUTH("auth"),

    /** POST holds and POST bookings (checkout): seat-locking writes, stricter per user to stop seat hoarding bots. */
    BOOKING_WRITES("booking-writes");

    private static final PathPatternParser PARSER = PathPatternParser.defaultInstance;
    private static final List<PathPattern> AUTH_PATHS = List.of(
            PARSER.parse("/api/v1/auth/login"), PARSER.parse("/api/v1/auth/register"));
    private static final List<PathPattern> BOOKING_WRITE_PATHS = List.of(
            PARSER.parse("/api/v1/shows/{showId}/holds"), PARSER.parse("/api/v1/bookings"));

    private final String id;

    RateLimitPolicy(String id) {
        this.id = id;
    }

    /** Short name used in configuration and as the prefix of the rate-limit key. */
    public String id() {
        return id;
    }

    /** Picks the policy for a request. Only POSTs are charged to the strict buckets. */
    public static RateLimitPolicy forRequest(HttpMethod method, String path) {
        if (!HttpMethod.POST.equals(method)) {
            return DEFAULT;
        }
        PathContainer container = PathContainer.parsePath(path);
        if (AUTH_PATHS.stream().anyMatch(p -> p.matches(container))) {
            return AUTH;
        }
        if (BOOKING_WRITE_PATHS.stream().anyMatch(p -> p.matches(container))) {
            return BOOKING_WRITES;
        }
        return DEFAULT;
    }

    /**
     * The bucket key: {@code <policy>:user:<userId>} for a valid token, otherwise {@code <policy>:ip:<address>}.
     * {@link #AUTH} is the exception: always the IP. Anyone can register accounts, so with a bucket per user every
     * account's token would buy another 10 login attempts from the same address (P17 W4).
     *
     * <p>Why the user id when there is one: many users can share one IP (an office NAT, a mobile carrier), and one user
     * can switch IPs; the user is who we want to limit. Anonymous callers only have an IP. The policy prefix matters
     * because RedisRateLimiter builds its Redis key from this string alone.
     */
    public String key(String userId, String clientIp) {
        return userId != null && this != AUTH ? id + ":user:" + userId : id + ":ip:" + clientIp;
    }
}
