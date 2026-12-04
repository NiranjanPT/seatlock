package com.seatlock.catalog.config;

import com.seatlock.common.web.CorrelationIds;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Gives every request a correlation id and writes one access-log line for it.
 *
 * <ul>
 *   <li><b>The id:</b> the caller's {@code X-Correlation-Id} (the gateway always sends one) if it is valid
 *       ({@link CorrelationIds#sanitize}: the same rule as the gateway, so the gateway's id is always kept), otherwise
 *       a new UUID.</li>
 *   <li><b>MDC:</b> it is put into the SLF4J MDC for the whole request, so every log line of the request carries it
 *       (plain text: {@code [service,id]}; JSON: a {@code correlationId} field). One servlet request runs on one
 *       thread, so a ThreadLocal MDC is enough here (the reactive gateway needs context propagation instead).</li>
 *   <li><b>Echoed</b> in the response header, so a client can quote it in a bug report.</li>
 *   <li><b>Access log:</b> {@code GET /api/v1/... → 200 12 ms} on the logger {@code com.seatlock.catalog.access}. Without
 *       it a request that succeeds quietly would leave no trace of its id in this service's log. Path only (query
 *       strings can contain personal data); probes and scrapes under {@code /actuator} are skipped (noise).</li>
 * </ul>
 *
 * <p>Runs first of all filters ({@link Ordered#HIGHEST_PRECEDENCE}), before Spring Security, so 401/403 responses and
 * their log lines carry the id too. The same class exists in each servlet service (like the JWT filter): the common
 * module stays free of Spring, and only the id rule itself is shared ({@link CorrelationIds}).
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationIdFilter extends OncePerRequestFilter {

    private static final Logger accessLog = LoggerFactory.getLogger("com.seatlock.catalog.access");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String correlationId = CorrelationIds.sanitize(request.getHeader(CorrelationIds.HEADER));
        MDC.put(CorrelationIds.MDC_KEY, correlationId);
        response.setHeader(CorrelationIds.HEADER, correlationId);
        long start = System.nanoTime();
        try {
            chain.doFilter(request, response);
        } finally {
            if (!request.getRequestURI().startsWith("/actuator")) {
                accessLog.info("{} {} → {} {} ms", request.getMethod(), request.getRequestURI(), response.getStatus(),
                        (System.nanoTime() - start) / 1_000_000);
            }
            MDC.remove(CorrelationIds.MDC_KEY);
        }
    }
}
