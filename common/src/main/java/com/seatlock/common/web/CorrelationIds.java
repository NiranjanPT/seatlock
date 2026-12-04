package com.seatlock.common.web;

import java.util.UUID;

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

    private CorrelationIds() {
        // constants and static helpers only
    }

    /** Creates a new random correlation ID (UUID v4 string). */
    public static String newId() {
        return UUID.randomUUID().toString();
    }
}
