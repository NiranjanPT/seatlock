package com.seatlock.gateway.error;

import java.util.Map;
import org.springframework.http.HttpStatus;

/**
 * A request the gateway itself refuses (401, 404, 400, 413, 429). Filters return it as a Mono error and
 * {@link ProblemDetailErrorHandler} turns it into an RFC 7807 response, so every refusal has the same shape and the
 * correlation id, without each filter writing JSON.
 *
 * @param slug    the problem type's last part, e.g. {@code unauthorized} → {@code urn:seatlock:problem:unauthorized}
 * @param headers extra response headers, e.g. {@code Retry-After} or {@code WWW-Authenticate}
 */
public class GatewayProblemException extends RuntimeException {

    private final HttpStatus status;
    private final String slug;
    private final String title;
    private final Map<String, String> headers;

    public GatewayProblemException(HttpStatus status, String slug, String title, String detail,
                                   Map<String, String> headers) {
        super(detail, null, false, false); // a refusal, not a bug: no stack trace to capture
        this.status = status;
        this.slug = slug;
        this.title = title;
        this.headers = Map.copyOf(headers);
    }

    public static GatewayProblemException unauthorized(String detail, boolean tokenWasSent) {
        // RFC 6750: tell the client it needs a bearer token, and whether the one it sent was rejected
        String challenge = tokenWasSent ? "Bearer error=\"invalid_token\"" : "Bearer";
        return new GatewayProblemException(HttpStatus.UNAUTHORIZED, "unauthorized", "Unauthorized", detail,
                Map.of("WWW-Authenticate", challenge));
    }

    public static GatewayProblemException notFound() {
        return new GatewayProblemException(HttpStatus.NOT_FOUND, "not-found", "Not Found",
                "No API resource at this path", Map.of());
    }

    public static GatewayProblemException badRequest(String detail) {
        return new GatewayProblemException(HttpStatus.BAD_REQUEST, "bad-request", "Bad Request", detail, Map.of());
    }

    public static GatewayProblemException payloadTooLarge(long maxBytes) {
        return new GatewayProblemException(HttpStatus.CONTENT_TOO_LARGE, "payload-too-large", "Payload Too Large",
                "Request body exceeds the limit of " + maxBytes + " bytes", Map.of());
    }

    public static GatewayProblemException tooManyRequests(long retryAfterSeconds) {
        return new GatewayProblemException(HttpStatus.TOO_MANY_REQUESTS, "rate-limited", "Too Many Requests",
                "Rate limit exceeded; retry after " + retryAfterSeconds + " s",
                Map.of("Retry-After", Long.toString(retryAfterSeconds)));
    }

    public HttpStatus status() {
        return status;
    }

    public String slug() {
        return slug;
    }

    public String title() {
        return title;
    }

    public Map<String, String> headers() {
        return headers;
    }
}
