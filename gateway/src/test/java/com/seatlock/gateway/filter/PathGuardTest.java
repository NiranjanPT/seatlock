package com.seatlock.gateway.filter;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.gateway.filter.PathGuard.Verdict;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PathGuardTest {

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({
            "/api/v1/movies,                          ALLOW",
            "/api/v1/shows/7c1e/seats,                ALLOW",
            "/api/v1/movies/search%20term,            ALLOW",
            "/ws,                                     ALLOW",
            "/internalised/thing,                     ALLOW",
            "/api/v1/internal/x,                      ALLOW",
            "/internal,                               NOT_FOUND",
            "/internal/v1/shows/1,                    NOT_FOUND",
            "/INTERNAL/v1/shows/1,                    NOT_FOUND",
            "/%69nternal/v1,                          NOT_FOUND",
            "/api/../internal/v1,                     BAD_REQUEST",
            "/api/v1/./movies,                        BAD_REQUEST",
            "/api/v1/shows/..%2Finternal,             BAD_REQUEST",
            "/api/v1/shows/%2E%2E/x,                  BAD_REQUEST",
            "/api/v1/shows/..%5Cinternal,             BAD_REQUEST",
            "/api/v1/shows\\..\\internal,             BAD_REQUEST",
            "/api/v1/shows;jsessionid=1,              BAD_REQUEST",
            "//internal,                              BAD_REQUEST",
            "/api/v1/movies%00,                       BAD_REQUEST",
            "/api/v1/movies/%zz,                      BAD_REQUEST",
    })
    void classifiesPaths(String rawPath, Verdict expected) {
        assertThat(PathGuard.check(rawPath)).isEqualTo(expected);
    }
}
