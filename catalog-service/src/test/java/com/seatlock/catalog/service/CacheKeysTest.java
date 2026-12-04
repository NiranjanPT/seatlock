package com.seatlock.catalog.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CacheKeysTest {

    @Test
    void searchKeyIsCompactUrlEncodedAndCaseInsensitive() {
        String key = CacheKeys.search(
                MovieSearch.of(" Monsoon Heist ", "Navi Mumbai", "sci-fi", "HINDI", LocalDate.of(2026, 12, 5)), 1, 20);

        assertThat(key).isEqualTo(
                "q=monsoon+heist&city=navi+mumbai&genre=Sci-Fi&language=hindi&date=2026-12-05&page=1&size=20");
        assertThat(key).doesNotContain(" ");
    }

    @Test
    void sameFiltersInDifferentCaseShareAKey() {
        assertThat(CacheKeys.search(MovieSearch.of(null, "PUNE", "ACTION", null, null), 0, 20))
                .isEqualTo(CacheKeys.search(MovieSearch.of(null, "pune", "action", null, null), 0, 20))
                .isEqualTo("q=&city=pune&genre=Action&language=&date=&page=0&size=20");
    }

    @Test
    void showtimesKey() {
        UUID movie = UUID.fromString("01a24007-3043-7481-8682-f493522dd7bc");

        assertThat(CacheKeys.showtimes(movie, "Navi Mumbai", LocalDate.of(2026, 12, 5)))
                .isEqualTo("01a24007-3043-7481-8682-f493522dd7bc&city=navi+mumbai&date=2026-12-05");
        assertThat(CacheKeys.showtimes(movie, null, null))
                .isEqualTo("01a24007-3043-7481-8682-f493522dd7bc&city=&date=");
    }
}
