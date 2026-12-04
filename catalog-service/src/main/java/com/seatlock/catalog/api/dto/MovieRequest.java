package com.seatlock.catalog.api.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;

/** Create or replace (PUT) a movie. The poster is set through the poster-upload endpoints instead. */
public record MovieRequest(
        @NotBlank @Size(max = 200) String title,
        @Size(max = 4000) String description,
        @NotBlank @Size(max = 40) String language,
        @NotNull @Size(min = 1, max = 10) List<@NotBlank @Size(max = 30) String> genres,
        @NotNull @Min(1) @Max(600) Integer durationMinutes,
        @Size(max = 10) String rating,
        LocalDate releaseDate) {
}
