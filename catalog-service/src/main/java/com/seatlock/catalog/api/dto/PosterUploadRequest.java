package com.seatlock.catalog.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Ask for an upload URL. {@code contentType} must be image/jpeg, image/png or image/webp. */
public record PosterUploadRequest(@NotBlank @Size(max = 100) String contentType) {
}
