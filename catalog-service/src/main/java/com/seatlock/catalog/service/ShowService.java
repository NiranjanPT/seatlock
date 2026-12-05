package com.seatlock.catalog.service;

import com.seatlock.catalog.api.ShowMapper;
import com.seatlock.catalog.api.TheatreMapper;
import com.seatlock.catalog.api.dto.ConflictingShow;
import com.seatlock.catalog.api.dto.MovieShowtimesResponse;
import com.seatlock.catalog.api.dto.ShowDetailsResponse;
import com.seatlock.catalog.api.dto.ShowRequest;
import com.seatlock.catalog.api.dto.ShowResponse;
import com.seatlock.catalog.api.dto.ShowtimeResponse;
import com.seatlock.catalog.config.CacheNames;
import com.seatlock.catalog.domain.Movie;
import com.seatlock.catalog.domain.Screen;
import com.seatlock.catalog.domain.SeatLayout;
import com.seatlock.catalog.domain.Show;
import com.seatlock.catalog.domain.Theatre;
import com.seatlock.catalog.repository.MovieRepository;
import com.seatlock.catalog.repository.ScreenRepository;
import com.seatlock.catalog.repository.SeatLayoutRepository;
import com.seatlock.catalog.repository.ShowRepository;
import com.seatlock.common.catalog.SeatCategory;
import com.seatlock.common.catalog.ShowSeatingInfo;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.Caching;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Scheduling shows, and the read models built from them (showtimes, show details, booking's seating info), cached in
 * Redis. Any show write also evicts movie search pages, because the city and date filters match movies through their
 * shows.
 */
@Service
@Transactional(readOnly = true)
public class ShowService {

    /** Name of the EXCLUDE constraint in V3__create_shows.sql. */
    static final String OVERLAP_CONSTRAINT = "ex_shows_screen_overlap";

    /** Used as "exclude no show" in the overlap query; UUIDv7 ids are never all zeros. */
    private static final UUID NO_SHOW = new UUID(0, 0);

    private final ShowRepository shows;
    private final MovieRepository movies;
    private final ScreenRepository screens;
    private final SeatLayoutRepository layouts;
    private final ShowMapper mapper;
    private final TheatreMapper theatreMapper;
    private final CatalogTime time;

    public ShowService(ShowRepository shows, MovieRepository movies, ScreenRepository screens,
            SeatLayoutRepository layouts, ShowMapper mapper, TheatreMapper theatreMapper, CatalogTime time) {
        this.shows = shows;
        this.movies = movies;
        this.screens = screens;
        this.layouts = layouts;
        this.mapper = mapper;
        this.theatreMapper = theatreMapper;
        this.time = time;
    }

    // ---------------------------------------------------------------- reads

    @Cacheable(cacheNames = CacheNames.SHOW, key = "#id")
    public ShowDetailsResponse get(UUID id) {
        Show show = findDetailed(id);
        return mapper.toDetails(show, layoutOf(show));
    }

    /** booking-service's view of a show: seats and prices (internal endpoint, CLAUDE.md decision 4). */
    @Cacheable(cacheNames = CacheNames.SHOW_SEATING, key = "#id")
    public ShowSeatingInfo seatingInfo(UUID id) {
        Show show = findDetailed(id);
        return mapper.toSeatingInfo(show, layoutOf(show));
    }

    /**
     * The movie's shows that have not started yet on {@code date}, optionally in one city, grouped by theatre.
     *
     * @param date a local date in the catalog time zone; required (the controller resolves "today"), because it is
     *             part of the cache key
     */
    @Cacheable(cacheNames = CacheNames.MOVIE_SHOWS,
            key = "T(com.seatlock.catalog.service.CacheKeys).showtimes(#movieId, #city, #date)")
    public MovieShowtimesResponse showtimes(UUID movieId, String city, LocalDate date) {
        if (!movies.existsById(movieId)) {
            throw new ResourceNotFoundException("Movie", movieId);
        }
        LocalDate day = Objects.requireNonNull(date, "date");
        CatalogTime.Window window = time.upcomingOn(day);
        List<Show> found = city == null
                ? shows.findForMovie(movieId, window.from(), window.until())
                : shows.findForMovieInCity(movieId, city, window.from(), window.until());

        // The query is ordered by theatre, so a LinkedHashMap keeps that order while grouping
        Map<Theatre, List<ShowtimeResponse>> byTheatre = new LinkedHashMap<>();
        for (Show show : found) {
            byTheatre.computeIfAbsent(show.getScreen().getTheatre(), t -> new ArrayList<>())
                    .add(mapper.toShowtime(show));
        }
        List<MovieShowtimesResponse.TheatreShowtimes> groups = byTheatre.entrySet().stream()
                .map(e -> new MovieShowtimesResponse.TheatreShowtimes(
                        theatreMapper.toResponse(e.getKey()), e.getValue()))
                .toList();
        return new MovieShowtimesResponse(movieId, day, groups);
    }

    // ---------------------------------------------------------------- admin writes

    @Transactional
    @CacheEvict(cacheNames = {CacheNames.MOVIES, CacheNames.MOVIE_SHOWS}, allEntries = true)
    public ShowResponse create(ShowRequest request) {
        Show show = schedule(null, request);
        return mapper.toResponse(show);
    }

    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = {CacheNames.SHOW, CacheNames.SHOW_SEATING}, key = "#id"),
            @CacheEvict(cacheNames = {CacheNames.MOVIES, CacheNames.MOVIE_SHOWS}, allEntries = true)})
    public ShowResponse update(UUID id, ShowRequest request) {
        Show show = find(id);
        requireNotStarted(show);
        // Only the start time and the prices may change. booking-service has seats (keyed by this screen's seat ids),
        // holds and bookings (with this movie's title) for the show, so moving it to another screen or movie would
        // leave them pointing at seats and a film the show no longer has.
        if (!show.getMovie().getId().equals(request.movieId()) || !show.getScreen().getId().equals(request.screenId())) {
            throw new ConflictException(ConflictException.Reason.SHOW_LOCKED, "Show " + id
                    + " keeps its movie and screen; delete it and schedule a new show to change them.");
        }
        return mapper.toResponse(schedule(show, request));
    }

    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = {CacheNames.SHOW, CacheNames.SHOW_SEATING}, key = "#id"),
            @CacheEvict(cacheNames = {CacheNames.MOVIES, CacheNames.MOVIE_SHOWS}, allEntries = true)})
    public void delete(UUID id) {
        Show show = find(id);
        requireNotStarted(show);
        shows.delete(show);
    }

    /**
     * Validates and saves a new ({@code existing == null}) or rescheduled show.
     * <ol>
     *   <li>The screen row is locked, so layout changes and other schedulings on this screen wait for us.</li>
     *   <li>The screen must have a layout, and every category in it needs a price.</li>
     *   <li>No other show on the screen may overlap; the DB exclusion constraint backs this check up.</li>
     * </ol>
     */
    private Show schedule(Show existing, ShowRequest request) {
        Movie movie = movies.findById(request.movieId())
                .orElseThrow(() -> new ResourceNotFoundException("Movie", request.movieId()));
        Screen screen = screens.findByIdForUpdate(request.screenId())
                .orElseThrow(() -> new ResourceNotFoundException("Screen", request.screenId()));
        SeatLayout layout = layouts.findByScreenId(screen.getId())
                .orElseThrow(() -> new InvalidRequestException("screen-without-layout", "Screen has no seat layout",
                        "Screen " + screen.getId() + " has no seat layout yet; create one before scheduling shows."));
        requirePricesFor(layout, request.prices());

        Show show = existing != null ? existing : new Show(movie, screen, request.startTime(), request.prices());
        if (existing != null) {
            existing.reschedule(movie, screen, request.startTime(), request.prices());
        }
        UUID excludeId = existing != null ? existing.getId() : NO_SHOW;
        List<Show> clashes = shows.findOverlapping(screen.getId(), show.getStartTime(), show.getEndTime(), excludeId);
        if (!clashes.isEmpty()) {
            throw overlap(screen, clashes.getFirst());
        }
        try {
            return shows.saveAndFlush(show);
        } catch (DataIntegrityViolationException e) {
            if (Constraints.violated(e, OVERLAP_CONSTRAINT)) {
                // Lost a race with a concurrent scheduling: the DB constraint caught it, we do not know which show won
                throw overlap(screen, null);
            }
            throw e;
        }
    }

    private static void requirePricesFor(SeatLayout layout, Map<SeatCategory, ?> prices) {
        Set<SeatCategory> missing = EnumSet.noneOf(SeatCategory.class);
        missing.addAll(layout.categories());
        missing.removeAll(prices.keySet());
        if (!missing.isEmpty()) {
            throw new InvalidRequestException("missing-prices", "Missing seat prices",
                    "The screen has " + missing + " seats, but the show has no price for them.");
        }
    }

    /**
     * A show that has started is history: its tickets were used (or refunded by booking's rules), and analytics
     * report on it. Neither rescheduling nor deleting it makes sense.
     */
    private void requireNotStarted(Show show) {
        if (!show.getStartTime().isAfter(time.now())) {
            throw new ConflictException(ConflictException.Reason.SHOW_STARTED,
                    "Show " + show.getId() + " has already started and can no longer be changed or deleted.");
        }
    }

    /** @param clash the show in the way, or null when only the database constraint knows */
    private static ConflictException overlap(Screen screen, Show clash) {
        String detail = "Screen " + screen.getId() + " already has a show during that time.";
        if (clash == null) {
            return new ConflictException(ConflictException.Reason.SHOW_OVERLAP, detail);
        }
        return new ConflictException(ConflictException.Reason.SHOW_OVERLAP,
                detail + " '" + clash.getMovie().getTitle() + "' runs from " + clash.getStartTime() + " to "
                        + clash.getEndTime() + ".",
                Map.of("conflictingShow", new ConflictingShow(clash.getId(), clash.getMovie().getTitle(),
                        clash.getStartTime(), clash.getEndTime())));
    }

    // ---------------------------------------------------------------- lookups

    private Show find(UUID id) {
        return shows.findById(id).orElseThrow(() -> new ResourceNotFoundException("Show", id));
    }

    private Show findDetailed(UUID id) {
        return shows.findDetailedById(id).orElseThrow(() -> new ResourceNotFoundException("Show", id));
    }

    /** Every show has a layout: scheduling requires one, and a layout cannot change while its screen has shows. */
    private SeatLayout layoutOf(Show show) {
        return layouts.findByScreenId(show.getScreen().getId()).orElseThrow(() ->
                new IllegalStateException("Show " + show.getId() + " has no seat layout"));
    }
}
