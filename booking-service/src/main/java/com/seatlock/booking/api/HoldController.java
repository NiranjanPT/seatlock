package com.seatlock.booking.api;

import com.seatlock.booking.api.dto.HoldRequest;
import com.seatlock.booking.api.dto.HoldResponse;
import com.seatlock.booking.config.AuthenticatedUser;
import com.seatlock.booking.config.OpenApiConfig;
import com.seatlock.booking.domain.SeatHold;
import com.seatlock.booking.service.HoldService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Seat holds, nested under their show (CLAUDE.md decision 1: the gateway routes {@code /api/v1/shows/*}{@code /holds/**}
 * to booking-service). The user always comes from the verified JWT, never from the request.
 */
@RestController
@RequestMapping("/api/v1/shows/{showId}/holds")
@Tag(name = "Seat holds")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
public class HoldController {

    private final HoldService holdService;
    private final BookingMapper mapper;

    public HoldController(HoldService holdService, BookingMapper mapper) {
        this.holdService = holdService;
        this.mapper = mapper;
    }

    @PostMapping
    @Operation(summary = "Hold seats for 5 minutes",
            description = "All requested seats or none. 409 seats-unavailable lists the seats that are taken.")
    ResponseEntity<HoldResponse> hold(@PathVariable UUID showId, @Valid @RequestBody HoldRequest request,
            @AuthenticationPrincipal AuthenticatedUser user) {
        SeatHold hold = holdService.hold(user.id(), showId, request.seatIds());
        URI location = UriComponentsBuilder.fromPath("/api/v1/shows/{showId}/holds/{holdId}")
                .buildAndExpand(showId, hold.getId()).toUri();
        return ResponseEntity.created(location).body(mapper.toResponse(hold));
    }

    /**
     * The caller's running hold for this show: 200 with the hold, or 204 when there is none (a normal answer, not an
     * error). The literal path wins over {@code /{holdId}}.
     */
    @GetMapping("/me")
    @Operation(summary = "Your active hold for this show",
            description = "200 with the hold while it runs; 204 when you hold no seats for this show.")
    ResponseEntity<HoldResponse> mine(@PathVariable UUID showId, @AuthenticationPrincipal AuthenticatedUser user) {
        return holdService.activeHold(user.id(), showId)
                .map(hold -> ResponseEntity.ok(mapper.toResponse(hold)))
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @GetMapping("/{holdId}")
    @Operation(summary = "One of your holds")
    HoldResponse get(@PathVariable UUID showId, @PathVariable UUID holdId,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return mapper.toResponse(holdService.getHold(user.id(), showId, holdId));
    }

    @DeleteMapping("/{holdId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Release a hold", description = "Idempotent: an already released or expired hold gives 204.")
    void release(@PathVariable UUID showId, @PathVariable UUID holdId,
            @AuthenticationPrincipal AuthenticatedUser user) {
        holdService.release(user.id(), showId, holdId);
    }
}
