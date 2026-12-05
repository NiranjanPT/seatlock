package com.seatlock.common.web;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Correlation ID conventions shared by the gateway, every service and the Kafka producers/consumers.
 *
 * <p>The gateway assigns an ID to each incoming request (or keeps the caller's one), forwards it in the
 * {@value #HEADER} header, services put it in the logging MDC under {@value #MDC_KEY}, and Kafka messages carry
 * it as a record header. One ID can then be searched across every log line of one user action.
 */
public final class CorrelationIds {

    /** HTTP header and Kafka record header name. */
    public static final String HEADER = "X-Correlation-Id";

    /** Key used in the SLF4J MDC so log patterns can print it. */
    public static final String MDC_KEY = "correlationId";

    /**
     * Name of the extra property in every RFC 7807 problem body that carries the request's id, so a user can quote the
     * id from an error message (the frontend shows it as "Ref").
     */
    public static final String PROBLEM_PROPERTY = "correlationId";

    /**
     * What an incoming id may look like: short and plain. Anything else (log-line injection with newlines, JSON
     * breaking quotes, megabyte-long values) is replaced, never logged.
     */
    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9._-]{1,100}");

    private CorrelationIds() {
        // constants and static helpers only
    }

    /** Creates a new random correlation ID (UUID v4 string). */
    public static String newId() {
        return UUID.randomUUID().toString();
    }

    /** Whether an incoming id may be used as is ({@code [A-Za-z0-9._-]{1,100}}). */
    public static boolean isValid(String id) {
        return id != null && VALID.matcher(id).matches();
    }

    /**
     * The id to use for a request or message: the incoming one (HTTP header, Kafka record header) if it is valid,
     * otherwise a new one. The same rule everywhere, so an id that passed the gateway is kept by every service.
     */
    public static String sanitize(String incoming) {
        return isValid(incoming) ? incoming : newId();
    }
}
