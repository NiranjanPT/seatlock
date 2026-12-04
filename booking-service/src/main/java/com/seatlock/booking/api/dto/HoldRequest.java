package com.seatlock.booking.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * Seats to hold, by id ({@code A7}: row letter + seat number). The configurable per-hold limit, duplicates and the
 * show's layout are checked by the service; {@code @Size(max = 50)} only caps absurd payloads.
 */
public record HoldRequest(
        @NotEmpty(message = "must contain at least one seat")
        @Size(max = 50, message = "must contain at most 50 seats")
        List<@NotBlank @Pattern(regexp = "[A-Z][1-9][0-9]?", message = "must be a seat id such as A7") String> seatIds) {
}
