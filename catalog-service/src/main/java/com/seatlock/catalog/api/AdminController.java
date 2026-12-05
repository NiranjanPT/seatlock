package com.seatlock.catalog.api;

import com.seatlock.catalog.api.dto.AdminOverviewResponse;
import com.seatlock.catalog.api.dto.AdminShowResponse;
import com.seatlock.catalog.api.dto.PageResponse;
import com.seatlock.catalog.config.OpenApiConfig;
import com.seatlock.catalog.service.AdminService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin-only reads behind the admin UI (P11): what the public API does not answer, such as counts for the first-run
 * checklist and a list of every show including past ones (which also tells the UI whether a movie or screen is locked).
 */
@RestController
@RequestMapping("/api/v1/admin")
@PreAuthorize("hasRole('ADMIN')")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
@Tag(name = "Admin")
public class AdminController {

    private final AdminService admin;

    public AdminController(AdminService admin) {
        this.admin = admin;
    }

    @GetMapping("/overview")
    @Operation(summary = "Counts for the admin home",
            description = "Theatres, screens (with a layout), movies (with a poster), shows (upcoming); never cached.")
    public AdminOverviewResponse overview() {
        return admin.overview();
    }

    @GetMapping("/shows")
    @Operation(summary = "List shows, past ones included",
            description = "Every filter is optional. from/to are inclusive local dates in the cinemas' zone. "
                    + "Ordered by start time.")
    public PageResponse<AdminShowResponse> shows(
            @RequestParam(required = false) UUID movieId,
            @RequestParam(required = false) UUID theatreId,
            @RequestParam(required = false) UUID screenId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "0") @Min(0) @Max(10_000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return admin.shows(movieId, theatreId, screenId, from, to, page, size);
    }
}
