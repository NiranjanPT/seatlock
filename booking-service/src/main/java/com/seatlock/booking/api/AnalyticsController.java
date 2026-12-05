package com.seatlock.booking.api;

import com.seatlock.booking.api.dto.DailyRevenue;
import com.seatlock.booking.api.dto.MovieRevenue;
import com.seatlock.booking.api.dto.ShowOccupancy;
import com.seatlock.booking.config.OpenApiConfig;
import com.seatlock.booking.service.AnalyticsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin analytics (ROLE_ADMIN, enforced in {@code SecurityConfig}). Under {@code /api/v1/analytics}, not
 * {@code /api/v1/admin}: the gateway routes the admin prefix to catalog-service.
 *
 * <p>Dates are calendar days in {@code seatlock.analytics.zone}, both ends inclusive; the default period is the last
 * 30 days.
 */
@RestController
@RequestMapping("/api/v1/analytics")
@Tag(name = "Analytics (admin)")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
public class AnalyticsController {

    private final AnalyticsService analytics;

    public AnalyticsController(AnalyticsService analytics) {
        this.analytics = analytics;
    }

    @GetMapping("/revenue/daily")
    @Operation(summary = "Confirmed bookings, seats and revenue per day (every day of the period, zeros included)")
    List<DailyRevenue> daily(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return analytics.revenueByDay(analytics.period(from, to));
    }

    @GetMapping("/revenue/movies")
    @Operation(summary = "Confirmed bookings, seats and revenue per movie, highest revenue first")
    List<MovieRevenue> movies(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return analytics.revenueByMovie(analytics.period(from, to));
    }

    @GetMapping("/occupancy")
    @Operation(summary = "Booked and held seats per show, as a share of all seats",
            description = "One show with showId, otherwise the most recent shows. With from and/or to (inclusive dates "
                    + "in the analytics zone, same rules as revenue), only shows starting in that period.")
    List<ShowOccupancy> occupancy(
            @RequestParam(required = false) UUID showId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit) {
        // Without from/to: the latest shows, as before the range existed, so existing clients see no change
        AnalyticsService.Period period = from == null && to == null ? null : analytics.period(from, to);
        return analytics.occupancy(showId, period, limit);
    }
}
