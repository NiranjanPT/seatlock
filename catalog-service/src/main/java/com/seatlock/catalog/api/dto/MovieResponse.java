package com.seatlock.catalog.api.dto;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Full movie details. */
public record MovieResponse(
        UUID id,
        String title,
        String description,
        String language,
        List<String> genres,
        int durationMinutes,
        String rating,
        LocalDate releaseDate) {
}
