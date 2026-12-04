package com.seatlock.booking.api;

import com.seatlock.booking.api.dto.SeatMapResponse;
import com.seatlock.booking.config.OpenApiConfig;
import com.seatlock.booking.service.HoldService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** A show's live seat states (the gateway routes {@code /api/v1/shows/*}{@code /seats/**} here, decision 1). */
@RestController
@Tag(name = "Seats")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
public class SeatController {

    private final HoldService holdService;
    private final BookingMapper mapper;

    public SeatController(HoldService holdService, BookingMapper mapper) {
        this.holdService = holdService;
        this.mapper = mapper;
    }

    @GetMapping("/api/v1/shows/{showId}/seats")
    @Operation(summary = "Seat states of a show", description = "AVAILABLE, HELD or BOOKED for every seat.")
    SeatMapResponse seats(@PathVariable UUID showId) {
        return new SeatMapResponse(showId, holdService.seatMap(showId).stream().map(mapper::toResponse).toList());
    }
}
