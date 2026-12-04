package com.seatlock.catalog.api.dto;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Full movie details.
 *
 * @param posterUrl {@code /api/v1/movies/{id}/poster} (a redirect to the image) or null if there is no poster yet
 */
public record MovieResponse(
        UUID id,
        String title,
        String description,
        String language,
        List<String> genres,
        int durationMinutes,
        String rating,
        LocalDate releaseDate,
        String posterUrl) {
}
