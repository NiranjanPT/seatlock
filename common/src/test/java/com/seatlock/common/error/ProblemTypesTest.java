package com.seatlock.common.error;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ProblemTypesTest {

    @Test
    void typesAreSeatLockUrns() {
        assertThat(ProblemTypes.of("seats-unavailable")).hasToString("urn:seatlock:problem:seats-unavailable");
    }

    @ParameterizedTest
    @CsvSource({
            "404, Not Found, not-found",
            "405, Method Not Allowed, method-not-allowed",
            "400, Bad Request, bad-request",
            "415, Unsupported Media Type, unsupported-media-type",
            "413, Content Too Large, content-too-large",
            "500, Internal Server Error, internal-error",
            "503, Service Unavailable, internal-error"})
    void frameworkErrorsGetOneSlugPerStatus(int status, String reasonPhrase, String slug) {
        assertThat(ProblemTypes.slugForStatus(status, reasonPhrase)).isEqualTo(slug);
    }

    @Test
    void anUnknownReasonPhraseStillGivesAValidSlug() {
        assertThat(ProblemTypes.slugForStatus(499, null)).isEqualTo("error");
        assertThat(ProblemTypes.slugForStatus(418, "I'm a teapot")).isEqualTo("i-m-a-teapot");
    }
}
