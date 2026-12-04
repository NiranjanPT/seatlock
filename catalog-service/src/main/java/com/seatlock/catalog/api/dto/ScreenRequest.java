package com.seatlock.catalog.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Create or rename a screen. Names are unique within a theatre (case-insensitive). */
public record ScreenRequest(@NotBlank @Size(max = 60) String name) {
}
