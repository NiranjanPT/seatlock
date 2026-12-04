package com.seatlock.booking.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.common.web.CorrelationIds;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.MDC;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@ExtendWith(OutputCaptureExtension.class)
class CorrelationIdFilterTest {

    private final CorrelationIdFilter filter = new CorrelationIdFilter();

    @Test
    void keepsAValidIncomingIdPutsItInTheMdcAndEchoesIt(CapturedOutput output) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/things");
        request.setQueryString("q=secret@example.com");
        request.addHeader(CorrelationIds.HEADER, "abc-123");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> mdcDuringRequest = new AtomicReference<>();

        filter.doFilter(request, response, new MockFilterChain(new jakarta.servlet.http.HttpServlet() {
            @Override
            protected void service(jakarta.servlet.http.HttpServletRequest req,
                    jakarta.servlet.http.HttpServletResponse res) {
                mdcDuringRequest.set(MDC.get(CorrelationIds.MDC_KEY));
                res.setStatus(201);
            }
        }));

        assertThat(mdcDuringRequest).hasValue("abc-123");
        assertThat(response.getHeader(CorrelationIds.HEADER)).isEqualTo("abc-123");
        assertThat(MDC.get(CorrelationIds.MDC_KEY)).as("cleared after the request").isNull();
        // One access-log line: method, path (never the query string), status
        assertThat(output).contains("GET /api/v1/things → 201").doesNotContain("secret@example.com");
    }

    @Test
    void replacesAMissingOrInvalidId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/things");
        request.addHeader(CorrelationIds.HEADER, "bad id\nwith newline");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());

        String id = response.getHeader(CorrelationIds.HEADER);
        assertThat(UUID.fromString(id).toString()).isEqualTo(id);
    }

    @Test
    void doesNotLogActuatorRequests(CapturedOutput output) throws Exception {
        filter.doFilter(new MockHttpServletRequest("GET", "/actuator/health/readiness"), new MockHttpServletResponse(),
                new MockFilterChain());

        assertThat(output).doesNotContain("/actuator/health/readiness");
    }
}
