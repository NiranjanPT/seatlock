package com.seatlock.catalog.api;

import com.seatlock.catalog.config.OpenApiConfig;
import com.seatlock.catalog.service.ShowService;
import com.seatlock.common.catalog.ShowSeatingInfo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Service-to-service API for booking-service (CLAUDE.md decision 4). booking calls it directly over the cluster
 * network, never through the gateway, which does not route {@code /internal/**}. It still needs a valid access token:
 * booking forwards the user's bearer token, and this service verifies it like any other (decision 6).
 */
@RestController
@RequestMapping("/internal/v1/shows")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
@Tag(name = "Internal (booking-service)")
public class InternalShowController {

    private final ShowService shows;

    public InternalShowController(ShowService shows) {
        this.shows = shows;
    }

    @GetMapping("/{id}")
    @Operation(summary = "A show's seats (with stable seat ids such as A7) and its price per seat category")
    public ShowSeatingInfo seating(@PathVariable UUID id) {
        return shows.seatingInfo(id);
    }
}
