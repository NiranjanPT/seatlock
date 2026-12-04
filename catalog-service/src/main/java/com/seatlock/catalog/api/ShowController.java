package com.seatlock.catalog.api;

import com.seatlock.catalog.api.dto.ShowDetailsResponse;
import com.seatlock.catalog.service.ShowService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public show details. Note the gateway (CLAUDE.md decision 1) sends {@code /api/v1/shows/*}{@code /seats} and
 * {@code /holds} to booking-service; catalog owns the rest of {@code /api/v1/shows/**}.
 */
@RestController
@RequestMapping("/api/v1/shows")
@Tag(name = "Shows")
public class ShowController {

    private final ShowService shows;

    public ShowController(ShowService shows) {
        this.shows = shows;
    }

    @GetMapping("/{id}")
    @Operation(summary = "Show details with seat layout and prices")
    public ShowDetailsResponse get(@PathVariable UUID id) {
        return shows.get(id);
    }
}
