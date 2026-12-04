package com.seatlock.catalog.api.dto;

import java.util.UUID;

public record TheatreResponse(UUID id, String name, String city, String address) {
}
