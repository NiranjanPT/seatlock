package com.seatlock.catalog.api;

import com.seatlock.catalog.api.dto.ScreenRequest;
import com.seatlock.catalog.api.dto.ScreenResponse;
import com.seatlock.catalog.api.dto.SeatLayoutRequest;
import com.seatlock.catalog.api.dto.SeatLayoutResponse;
import com.seatlock.catalog.api.dto.TheatreRequest;
import com.seatlock.catalog.api.dto.TheatreResponse;
import com.seatlock.catalog.config.OpenApiConfig;
import com.seatlock.catalog.service.TheatreService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Theatre, screen and seat-layout writes. ADMIN only. */
@RestController
@RequestMapping("/api/v1/theatres")
@PreAuthorize("hasRole('ADMIN')")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
@Tag(name = "Theatres (admin)")
public class TheatreAdminController {

    private final TheatreService theatres;

    public TheatreAdminController(TheatreService theatres) {
        this.theatres = theatres;
    }

    @PostMapping
    public ResponseEntity<TheatreResponse> create(@Valid @RequestBody TheatreRequest request) {
        TheatreResponse created = theatres.create(request);
        return ResponseEntity.created(URI.create("/api/v1/theatres/" + created.id())).body(created);
    }

    @PutMapping("/{id}")
    public TheatreResponse update(@PathVariable UUID id, @Valid @RequestBody TheatreRequest request) {
        return theatres.update(id, request);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        theatres.delete(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{theatreId}/screens")
    public ResponseEntity<ScreenResponse> addScreen(
            @PathVariable UUID theatreId, @Valid @RequestBody ScreenRequest request) {
        ScreenResponse created = theatres.addScreen(theatreId, request);
        return ResponseEntity.created(URI.create("/api/v1/theatres/" + theatreId + "/screens/" + created.id()))
                .body(created);
    }

    @PutMapping("/{theatreId}/screens/{screenId}")
    public ScreenResponse renameScreen(
            @PathVariable UUID theatreId, @PathVariable UUID screenId, @Valid @RequestBody ScreenRequest request) {
        return theatres.renameScreen(theatreId, screenId, request);
    }

    @DeleteMapping("/{theatreId}/screens/{screenId}")
    public ResponseEntity<Void> deleteScreen(@PathVariable UUID theatreId, @PathVariable UUID screenId) {
        theatres.deleteScreen(theatreId, screenId);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/{theatreId}/screens/{screenId}/layout")
    @Operation(summary = "Seat-layout builder: create or replace a screen's seat map",
            description = "Rows A–Z (front first), one category per row, aisle columns and single-cell gaps. "
                    + "409 once the screen has shows.")
    public SeatLayoutResponse putLayout(
            @PathVariable UUID theatreId, @PathVariable UUID screenId, @Valid @RequestBody SeatLayoutRequest request) {
        return theatres.putLayout(theatreId, screenId, request);
    }
}
