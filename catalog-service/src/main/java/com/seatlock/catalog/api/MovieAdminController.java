package com.seatlock.catalog.api;

import com.seatlock.catalog.api.dto.MovieRequest;
import com.seatlock.catalog.api.dto.MovieResponse;
import com.seatlock.catalog.api.dto.PosterConfirmRequest;
import com.seatlock.catalog.api.dto.PosterUploadRequest;
import com.seatlock.catalog.api.dto.PosterUploadResponse;
import com.seatlock.catalog.config.OpenApiConfig;
import com.seatlock.catalog.service.MovieService;
import com.seatlock.catalog.service.PosterService;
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

/** Movie writes. ADMIN only: enforced here by {@code @PreAuthorize}, on top of the URL rule in SecurityConfig. */
@RestController
@RequestMapping("/api/v1/movies")
@PreAuthorize("hasRole('ADMIN')")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
@Tag(name = "Movies (admin)")
public class MovieAdminController {

    private final MovieService movies;
    private final PosterService posters;

    public MovieAdminController(MovieService movies, PosterService posters) {
        this.movies = movies;
        this.posters = posters;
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

    @PostMapping("/{id}/poster/upload-url")
    @Operation(summary = "Get a presigned URL to upload a poster (step 1 of 2)",
            description = "PUT the image to uploadUrl with the returned headers, then confirm the key.")
    public PosterUploadResponse posterUploadUrl(
            @PathVariable UUID id, @Valid @RequestBody PosterUploadRequest request) {
        return posters.createUploadUrl(id, request.contentType());
    }

    @PutMapping("/{id}/poster")
    @Operation(summary = "Confirm an uploaded poster (step 2 of 2)",
            description = "Checks the object exists, is JPEG/PNG/WebP and within the size limit.")
    public MovieResponse confirmPoster(@PathVariable UUID id, @Valid @RequestBody PosterConfirmRequest request) {
        return posters.confirm(id, request.key());
    }

    @DeleteMapping("/{id}/poster")
    @Operation(summary = "Remove the movie's poster",
            description = "The movie shows the placeholder again; the object is deleted after commit. 404 if none.")
    public ResponseEntity<Void> removePoster(@PathVariable UUID id) {
        posters.remove(id);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        movies.delete(id);
        return ResponseEntity.noContent().build();
    }
}
