package com.seatlock.catalog.service;

import com.seatlock.catalog.api.MovieMapper;
import com.seatlock.catalog.api.dto.MovieRequest;
import com.seatlock.catalog.api.dto.MovieResponse;
import com.seatlock.catalog.api.dto.MovieSummaryResponse;
import com.seatlock.catalog.api.dto.PageResponse;
import com.seatlock.catalog.config.CacheNames;
import com.seatlock.catalog.domain.Genres;
import com.seatlock.catalog.domain.Movie;
import com.seatlock.catalog.repository.MovieRepository;
import com.seatlock.catalog.repository.MovieSpecifications;
import com.seatlock.catalog.repository.ShowRepository;
import java.time.Instant;
import java.util.UUID;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.Caching;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Movie search, details and admin CRUD. Reads are cached in Redis ({@link CacheNames}); every write evicts exactly the
 * caches whose content it can change.
 */
@Service
@Transactional(readOnly = true)
public class MovieService {

    /**
     * Newest releases first; title and id make the order total, so paging never skips or repeats a movie.
     *
     * <p>Property names as strings on purpose. Spring Data's typed alternative, {@code Sort.sort(Movie.class).by(
     * Movie::getReleaseDate)}, records the getter call on a CGLIB proxy of the entity, and Spring then logs a WARN for
     * every {@code final} method it cannot proxy ({@code Movie.update}, final because the constructor calls it). A
     * mistyped name still fails fast: the paging ITs run every sort against PostgreSQL.
     */
    private static final Sort SEARCH_ORDER = Sort.by(
            Sort.Order.desc("releaseDate").nullsLast(), Sort.Order.asc("title"), Sort.Order.asc("id"));

    private final MovieRepository movies;
    private final ShowRepository shows;
    private final MovieMapper mapper;
    private final CatalogTime time;
    private final PosterObjects posters;

    public MovieService(MovieRepository movies, ShowRepository shows, MovieMapper mapper, CatalogTime time,
            PosterObjects posters) {
        this.movies = movies;
        this.shows = shows;
        this.mapper = mapper;
        this.time = time;
        this.posters = posters;
    }

    /**
     * City and date filters look at shows: "showing in Pune" means it has an upcoming show in Pune, and "on 10 Dec"
     * means it has a show on that local date that has not started yet.
     *
     * <p>Only browsing is cached, not free-text title searches ({@code condition}). Browsing (city, genre, language,
     * date, page) has few distinct combinations that many users repeat. Typed queries are a long tail that is rarely
     * repeated, and anyone could send endless distinct ones: each would become a Redis key in the same Redis that holds
     * booking's seat locks, which runs with {@code noeviction}.
     */
    @Cacheable(cacheNames = CacheNames.MOVIES, condition = "#search.query() == null",
            key = "T(com.seatlock.catalog.service.CacheKeys).search(#search, #page, #size)")
    public PageResponse<MovieSummaryResponse> search(MovieSearch search, int page, int size) {
        Instant showsFrom = null;
        Instant showsUntil = null;
        if (search.date() != null) {
            CatalogTime.Window window = time.upcomingOn(search.date());
            showsFrom = window.from();
            showsUntil = window.until();
        } else if (search.city() != null) {
            showsFrom = time.now();
        }
        var spec = MovieSpecifications.search(search.query(), search.language(), search.genre(), search.city(),
                showsFrom, showsUntil);
        return PageResponse.of(movies.findAll(spec, PageRequest.of(page, size, SEARCH_ORDER)), mapper::toSummary);
    }

    @Cacheable(cacheNames = CacheNames.MOVIE, key = "#id")
    public MovieResponse get(UUID id) {
        return mapper.toResponse(find(id));
    }

    /** A new movie can appear in any search page. */
    @Transactional
    @CacheEvict(cacheNames = {CacheNames.MOVIES, CacheNames.MOVIE_FILTERS}, allEntries = true)
    public MovieResponse create(MovieRequest request) {
        Movie movie = new Movie(request.title().trim(), request.description(), request.language().trim(),
                Genres.normalise(request.genres()), request.durationMinutes(), request.rating(), request.releaseDate());
        return mapper.toResponse(movies.save(movie));
    }

    /**
     * Changes the movie's details, its search entries, the movie summary embedded in show details, and the title
     * booking-service copies from the seating info into every new booking.
     */
    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = CacheNames.MOVIE, key = "#id"),
            @CacheEvict(cacheNames = {CacheNames.MOVIES, CacheNames.SHOW, CacheNames.SHOW_SEATING,
                    CacheNames.MOVIE_FILTERS}, allEntries = true)})
    public MovieResponse update(UUID id, MovieRequest request) {
        Movie movie = find(id);
        // A show's end time is start + duration, stored so the database can refuse overlapping shows on a screen
        // (ex_shows_screen_overlap). Changing the duration under existing shows would leave those end times stale and
        // let a new show overlap one that now runs longer, so it is refused, like a layout change under shows.
        if (movie.getDurationMinutes() != request.durationMinutes() && shows.existsByMovieId(id)) {
            throw new ConflictException(ConflictException.Reason.DURATION_LOCKED,
                    "Movie " + id + " has shows, so its duration can no longer change.");
        }
        movie.update(request.title().trim(), request.description(), request.language().trim(),
                Genres.normalise(request.genres()), request.durationMinutes(), request.rating(), request.releaseDate());
        // saveAndFlush: a stale @Version fails here, inside the method, instead of at commit
        return mapper.toResponse(movies.saveAndFlush(movie));
    }

    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = CacheNames.MOVIE, key = "#id"),
            @CacheEvict(cacheNames = {CacheNames.MOVIES, CacheNames.MOVIE_FILTERS}, allEntries = true)})
    public void delete(UUID id) {
        Movie movie = find(id);
        if (shows.existsByMovieId(id)) {
            throw new ConflictException(ConflictException.Reason.RESOURCE_IN_USE,
                    "Movie " + id + " has shows; delete its shows first.");
        }
        movies.delete(movie);
        if (movie.getPosterKey() != null) {
            posters.deleteAfterCommit(movie.getPosterKey()); // the bucket keeps nothing of a deleted movie
        }
    }

    Movie find(UUID id) {
        return movies.findById(id).orElseThrow(() -> new ResourceNotFoundException("Movie", id));
    }
}
