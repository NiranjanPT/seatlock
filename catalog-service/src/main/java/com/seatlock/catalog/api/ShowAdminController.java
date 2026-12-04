package com.seatlock.catalog.api;

import com.seatlock.catalog.api.dto.ShowRequest;
import com.seatlock.catalog.api.dto.ShowResponse;
import com.seatlock.catalog.config.OpenApiConfig;
import com.seatlock.catalog.service.ShowService;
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

/** Scheduling shows. ADMIN only. */
@RestController
@RequestMapping("/api/v1/shows")
@PreAuthorize("hasRole('ADMIN')")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
@Tag(name = "Shows (admin)")
public class ShowAdminController {

    private final ShowService shows;

    public ShowAdminController(ShowService shows) {
        this.shows = shows;
    }

    @PostMapping
    @Operation(summary = "Schedule a show",
            description = "400 if the screen has no layout or a seat category has no price; 409 if it overlaps.")
    public ResponseEntity<ShowResponse> create(@Valid @RequestBody ShowRequest request) {
        ShowResponse created = shows.create(request);
        return ResponseEntity.created(URI.create("/api/v1/shows/" + created.id())).body(created);
    }

    @PutMapping("/{id}")
    public ShowResponse update(@PathVariable UUID id, @Valid @RequestBody ShowRequest request) {
        return shows.update(id, request);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        shows.delete(id);
        return ResponseEntity.noContent().build();
    }
}
