package com.seatlock.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.seatlock.booking.client.CatalogClient;
import com.seatlock.booking.client.CatalogUnavailableException;
import com.seatlock.booking.service.ResourceNotFoundException;
import com.seatlock.common.catalog.SeatCategory;
import com.seatlock.common.catalog.ShowSeatingInfo;
import com.seatlock.common.web.CorrelationIds;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * booking → catalog over real HTTP (WireMock): the contract, token relay, the cache, and every failure turning into a
 * clear 404 or 503 instead of a hung thread.
 */
class CatalogClientIT extends AbstractIntegrationTest {

    @Autowired
    CatalogClient catalogClient;

    private String authorization;

    /** Simulates "inside an HTTP request from a signed-in user", which is when booking calls catalog. */
    @BeforeEach
    void bindIncomingRequest() {
        authorization = bearer(tokenFor(UUID.randomUUID()));
        MockHttpServletRequest incoming = new MockHttpServletRequest();
        incoming.addHeader(HttpHeaders.AUTHORIZATION, authorization);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(incoming));
        // What CorrelationIdFilter does for a real request
        MDC.put(CorrelationIds.MDC_KEY, "it-catalog-client");
    }

    @AfterEach
    void unbindIncomingRequest() {
        RequestContextHolder.resetRequestAttributes();
        MDC.remove(CorrelationIds.MDC_KEY);
    }

    @Test
    void readsTheSharedContractAndForwardsTheCallersTokenAndCorrelationId() {
        ShowSeatingInfo show = catalog.newShow();

        ShowSeatingInfo seating = catalogClient.getSeating(show.showId());

        assertThat(seating).isEqualTo(show);
        assertThat(seating.prices()).containsEntry(SeatCategory.GOLD, CatalogStub.GOLD_PRICE);
        assertThat(catalog.requestsFor(show.showId())).singleElement()
                .satisfies(request -> {
                    assertThat(request.getHeader(HttpHeaders.AUTHORIZATION)).isEqualTo(authorization);
                    assertThat(request.getHeader(CorrelationIds.HEADER)).isEqualTo("it-catalog-client");
                });
    }

    @Test
    void cachesAShowSoRepeatedReadsMakeOneCall() {
        ShowSeatingInfo show = catalog.newShow();

        catalogClient.getSeating(show.showId());
        catalogClient.getSeating(show.showId());
        catalogClient.getSeating(show.showId());

        assertThat(catalog.requestsFor(show.showId())).hasSize(1);
    }

    @Test
    void anUnknownShowIsNotFoundAndNotCached() {
        UUID showId = catalog.missingShow();

        assertThatThrownBy(() -> catalogClient.getSeating(showId)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> catalogClient.getSeating(showId)).isInstanceOf(ResourceNotFoundException.class);
        assertThat(catalog.requestsFor(showId)).hasSize(2);
    }

    @Test
    void aSlowCatalogTimesOutInsteadOfBlocking() {
        UUID showId = catalog.slowShow(3_000);   // the test read timeout is 1 s

        long start = System.nanoTime();
        assertThatThrownBy(() -> catalogClient.getSeating(showId))
                .isInstanceOf(CatalogUnavailableException.class);
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(2_500);
    }

    @Test
    void aFailingCatalogIsReportedAsUnavailable() {
        UUID showId = catalog.brokenShow();

        assertThatThrownBy(() -> catalogClient.getSeating(showId))
                .isInstanceOf(CatalogUnavailableException.class);
    }
}
