package com.seatlock.catalog.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Confirm an uploaded poster: {@code key} as returned by the upload-URL call. */
public record PosterConfirmRequest(@NotBlank @Size(max = 300) String key) {
}
