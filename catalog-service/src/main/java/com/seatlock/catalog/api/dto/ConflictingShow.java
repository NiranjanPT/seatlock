package com.seatlock.catalog.api.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * The show that is in the way, sent as the {@code conflictingShow} property of a {@code show-overlap} 409, so the
 * admin UI can say "Audi 1 already has Orbit Nine from 2:00 to 4:10 pm" instead of only "times overlap".
 */
public record ConflictingShow(UUID id, String movieTitle, Instant startTime, Instant endTime) {
}
