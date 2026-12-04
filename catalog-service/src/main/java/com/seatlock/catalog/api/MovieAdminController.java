package com.seatlock.catalog.api;

import com.seatlock.catalog.api.dto.MovieRequest;
import com.seatlock.catalog.api.dto.MovieResponse;
import com.seatlock.catalog.config.OpenApiConfig;
import com.seatlock.catalog.service.MovieService;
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

/** Movie writes. ADMIN only: enforced here by {@code @PreAuthorize}, on top of the URL rule in SecurityConfig. */
@RestController
@RequestMapping("/api/v1/movies")
@PreAuthorize("hasRole('ADMIN')")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
@Tag(name = "Movies (admin)")
public class MovieAdminController {

    private final MovieService movies;

    public MovieAdminController(MovieService movies) {
        this.movies = movies;
    }

    @PostMapping
    public ResponseEntity<MovieResponse> create(@Valid @RequestBody MovieRequest request) {
        MovieResponse created = movies.create(request);
        return ResponseEntity.created(URI.create("/api/v1/movies/" + created.id())).body(created);
    }

    @PutMapping("/{id}")
    public MovieResponse update(@PathVariable UUID id, @Valid @RequestBody MovieRequest request) {
        return movies.update(id, request);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        movies.delete(id);
        return ResponseEntity.noContent().build();
    }
}
