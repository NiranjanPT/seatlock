package com.seatlock.catalog.api.dto;

import java.util.List;
import java.util.UUID;

/** A theatre with its screens. */
public record TheatreDetailsResponse(UUID id, String name, String city, String address, List<ScreenResponse> screens) {
}
