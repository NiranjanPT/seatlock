package com.seatlock.catalog.api;

import com.seatlock.catalog.api.dto.MovieResponse;
import com.seatlock.catalog.api.dto.MovieShowtimesResponse;
import com.seatlock.catalog.api.dto.MovieSummaryResponse;
import com.seatlock.catalog.api.dto.PageResponse;
import com.seatlock.catalog.service.MovieSearch;
import com.seatlock.catalog.service.MovieService;
import com.seatlock.catalog.service.ShowService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Public movie browsing: no token needed. */
@RestController
@RequestMapping("/api/v1/movies")
@Tag(name = "Movies")
public class MovieController {

    private final MovieService movies;
    private final ShowService shows;

    public MovieController(MovieService movies, ShowService shows) {
        this.movies = movies;
        this.shows = shows;
    }

    /**
     * Page and size are plain parameters with limits, and the sort order is fixed: accepting a client {@code sort}
     * would let an unknown property name cause a 500 and multiply the cache keys.
     */
    @GetMapping
    @Operation(summary = "Search movies",
            description = "All filters are optional. city/date match movies with an upcoming show there/then.")
    public PageResponse<MovieSummaryResponse> search(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String city,
            @RequestParam(required = false) String genre,
            @RequestParam(required = false) String language,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(defaultValue = "0") @Min(0) @Max(10_000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
        return movies.search(MovieSearch.of(q, city, genre, language, date), page, size);
    }

    @GetMapping("/{id}")
    @Operation(summary = "Movie details")
    public MovieResponse get(@PathVariable UUID id) {
        return movies.get(id);
    }

    @GetMapping("/{id}/shows")
    @Operation(summary = "Upcoming shows of a movie on one day, grouped by theatre",
            description = "date defaults to today (cinema time zone); city is optional.")
    public MovieShowtimesResponse showtimes(
            @PathVariable UUID id,
            @RequestParam(required = false) String city,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return shows.showtimes(id, city == null || city.isBlank() ? null : city.trim(), date);
    }
}
