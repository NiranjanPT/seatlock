package com.seatlock.catalog.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class GenresTest {

    @Test
    void capitalisesEveryWordIncludingAfterAHyphen() {
        assertThat(Genres.normalise(" sci-fi ")).isEqualTo("Sci-Fi");
        assertThat(Genres.normalise("SCIENCE FICTION")).isEqualTo("Science Fiction");
        assertThat(Genres.normalise("drama")).isEqualTo("Drama");
    }

    @Test
    void dropsDuplicatesKeepingTheFirstPosition() {
        assertThat(Genres.normalise(List.of("comedy", "Drama", "COMEDY"))).containsExactly("Comedy", "Drama");
    }
}
