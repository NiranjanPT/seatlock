package com.seatlock.catalog.api.dto;

import java.time.Instant;
import java.util.Map;

/**
 * A presigned upload: {@code PUT} the image bytes to {@code uploadUrl} with exactly {@code headers} before
 * {@code expiresAt}, then confirm with {@code PUT /api/v1/movies/{id}/poster {"key": ...}}.
 */
public record PosterUploadResponse(
        String uploadUrl,
        String method,
        Map<String, String> headers,
        String key,
        Instant expiresAt) {
}
