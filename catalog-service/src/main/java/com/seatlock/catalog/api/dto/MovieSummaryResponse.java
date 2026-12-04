package com.seatlock.catalog.api.dto;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** A movie in a list: everything except the long description. */
public record MovieSummaryResponse(
        UUID id,
        String title,
        String language,
        List<String> genres,
        int durationMinutes,
        String rating,
        LocalDate releaseDate) {
}
