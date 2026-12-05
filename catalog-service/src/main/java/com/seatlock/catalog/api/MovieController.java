package com.seatlock.catalog.api;

import com.seatlock.catalog.api.dto.MovieFiltersResponse;
import com.seatlock.catalog.api.dto.MovieResponse;
import com.seatlock.catalog.api.dto.MovieShowtimesResponse;
import com.seatlock.catalog.api.dto.MovieSummaryResponse;
import com.seatlock.catalog.api.dto.PageResponse;
import com.seatlock.catalog.service.CatalogTime;
import com.seatlock.catalog.service.FilterOptionsService;
import com.seatlock.catalog.service.MovieSearch;
import com.seatlock.catalog.service.MovieService;
import com.seatlock.catalog.service.PosterService;
import com.seatlock.catalog.service.ShowService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.Duration;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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

    /**
     * Longest accepted text filter. Real titles, cities, genres and languages are far shorter; the limit keeps
     * arbitrary client input out of database queries, logs and Redis keys.
     */
    static final int MAX_FILTER_LENGTH = 100;

    private final MovieService movies;
    private final FilterOptionsService filterOptions;
    private final ShowService shows;
    private final PosterService posters;

    private final CatalogTime time;

    public MovieController(MovieService movies, FilterOptionsService filterOptions, ShowService shows,
            PosterService posters, CatalogTime time) {
        this.movies = movies;
        this.filterOptions = filterOptions;
        this.shows = shows;
        this.posters = posters;
        this.time = time;
    }

    /**
     * Page and size are plain parameters with limits, and the sort order is fixed: accepting a client {@code sort}
     * would let an unknown property name cause a 500 and multiply the cache keys.
     */
    @GetMapping
    @Operation(summary = "Search movies",
            description = "All filters are optional. city/date match movies with an upcoming show there/then.")
    public PageResponse<MovieSummaryResponse> search(
            @RequestParam(required = false) @Size(max = MAX_FILTER_LENGTH) String q,
            @RequestParam(required = false) @Size(max = MAX_FILTER_LENGTH) String city,
            @RequestParam(required = false) @Size(max = MAX_FILTER_LENGTH) String genre,
            @RequestParam(required = false) @Size(max = MAX_FILTER_LENGTH) String language,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(defaultValue = "0") @Min(0) @Max(10_000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
        return movies.search(MovieSearch.of(q, city, genre, language, date), page, size);
    }

    /** A literal path, so Spring prefers it over {@code /{id}} (which would otherwise fail to parse "filters"). */
    @GetMapping("/filters")
    @Operation(summary = "Filter options for browsing",
            description = "Distinct theatre cities, movie genres and movie languages, each sorted ignoring case.")
    public MovieFiltersResponse filters() {
        return filterOptions.filters();
    }

    @GetMapping("/{id}")
    @Operation(summary = "Movie details")
    public MovieResponse get(@PathVariable UUID id) {
        return movies.get(id);
    }

    /**
     * Use as an {@code <img src>}: answers 302 with a short-lived presigned URL of the image in S3/MinIO. The browser
     * may reuse the redirect for the URL's lifetime minus a safety margin ({@link PosterService#redirectMaxAge}, 14 of
     * 15 min), so a cached redirect never points at an expired URL. {@code private}: the URL is signed, so shared caches
     * (proxies, CDNs) must not keep it. The {@code ?v=} in the poster URL changes with every new poster, so a cached
     * redirect never shows an old image.
     */
    @GetMapping("/{id}/poster")
    @Operation(summary = "Redirect (302) to the movie's poster image", description = "404 if it has no poster.")
    public ResponseEntity<Void> poster(@PathVariable UUID id) {
        Duration reuseFor = posters.redirectMaxAge();
        CacheControl cache = reuseFor.isPositive() ? CacheControl.maxAge(reuseFor).cachePrivate()
                : CacheControl.noStore();
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(posters.downloadUrl(id))
                .cacheControl(cache)
                .build();
    }

    @GetMapping("/{id}/shows")
    @Operation(summary = "Upcoming shows of a movie on one day, grouped by theatre",
            description = "date defaults to today (cinema time zone); city is optional.")
    public MovieShowtimesResponse showtimes(
            @PathVariable UUID id,
            @RequestParam(required = false) @Size(max = MAX_FILTER_LENGTH) String city,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        // "No date" means today in the cinemas' time zone. Resolved here, before the cached call, so the cache key
        // always holds a real date: a key "date=" would keep serving yesterday's list for a while after midnight.
        return shows.showtimes(id, city == null || city.isBlank() ? null : city.trim(),
                date != null ? date : time.today());
    }
}
