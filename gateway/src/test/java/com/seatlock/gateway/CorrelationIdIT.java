package com.seatlock.gateway;

import static com.seatlock.gateway.support.BackendStubs.CATALOG;
import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.gateway.support.AbstractGatewayIT;
import com.seatlock.gateway.support.BackendStubs;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.reactive.server.EntityExchangeResult;

/** X-Correlation-Id: generated or kept, forwarded to the backend, returned to the client and written to the logs. */
@ExtendWith(OutputCaptureExtension.class)
class CorrelationIdIT extends AbstractGatewayIT {

    private static final String HEADER = "X-Correlation-Id";

    @Test
    void generatesAnIdForwardsAndReturnsIt() {
        EntityExchangeResult<byte[]> result = client.get().uri("/api/v1/movies")
                .exchange()
                .expectStatus().isOk()
                .expectBody().returnResult();

        String returned = result.getResponseHeaders().getFirst(HEADER);
        assertThat(UUID.fromString(returned)).as("a UUID").isNotNull();
        assertThat(result.getResponseHeaders().get(HEADER)).as("exactly one value").hasSize(1);
        assertThat(BackendStubs.requests(CATALOG).getFirst().getHeader(HEADER)).isEqualTo(returned);
    }

    @Test
    void keepsAValidIncomingId() {
        client.get().uri("/api/v1/movies")
                .header(HEADER, "smoke-p6.abc_123")
                .exchange()
                .expectHeader().valueEquals(HEADER, "smoke-p6.abc_123");

        assertThat(BackendStubs.requests(CATALOG).getFirst().getHeader(HEADER)).isEqualTo("smoke-p6.abc_123");
    }

    @ParameterizedTest
    @ValueSource(strings = {"has space", "semi;colon", "<script>", "unicode-é"})
    void replacesAnInvalidIncomingId(String invalid) {
        String returned = client.get().uri("/api/v1/movies")
                .header(HEADER, invalid)
                .exchange()
                .expectBody().returnResult().getResponseHeaders().getFirst(HEADER);

        assertThat(returned).isNotEqualTo(invalid);
        assertThat(UUID.fromString(returned)).isNotNull();
        assertThat(BackendStubs.requests(CATALOG).getFirst().getHeader(HEADER)).isEqualTo(returned);
    }

    @Test
    void replacesAnOverlongIncomingId() {
        String tooLong = "a".repeat(101);
        String returned = client.get().uri("/api/v1/movies")
                .header(HEADER, tooLong)
                .exchange()
                .expectBody().returnResult().getResponseHeaders().getFirst(HEADER);

        assertThat(returned).isNotEqualTo(tooLong).hasSize(36);
    }

    @Test
    void refusalsCarryTheIdInHeaderAndBody() {
        client.get().uri("/api/v1/bookings/me") // no token → 401
                .header(HEADER, "refused-1")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals(HEADER, "refused-1")
                .expectBody().jsonPath("$.correlationId").isEqualTo("refused-1");

        client.get().uri("/no/such/path")
                .header(HEADER, "refused-2")
                .exchange()
                .expectStatus().isNotFound()
                .expectHeader().valueEquals(HEADER, "refused-2")
                .expectBody().jsonPath("$.correlationId").isEqualTo("refused-2");
    }

    @Test
    void accessLogLineCarriesTheIdInTheMdc(CapturedOutput output) {
        client.get().uri("/api/v1/movies")
                .header(HEADER, "log-check-42")
                .exchange()
                .expectStatus().isOk();

        // Log pattern "%5p [gateway,<correlationId>]": the id comes from the MDC, not from the message text
        assertThat(output.getOut()).containsPattern("INFO \\[gateway,log-check-42\\].*GET /api/v1/movies → 200 route=catalog");
    }
}
