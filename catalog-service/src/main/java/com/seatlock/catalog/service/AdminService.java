package com.seatlock.catalog.service;

import com.seatlock.catalog.api.ShowMapper;
import com.seatlock.catalog.api.dto.AdminOverviewResponse;
import com.seatlock.catalog.api.dto.AdminShowResponse;
import com.seatlock.catalog.api.dto.PageResponse;
import com.seatlock.catalog.repository.MovieRepository;
import com.seatlock.catalog.repository.ScreenRepository;
import com.seatlock.catalog.repository.SeatLayoutRepository;
import com.seatlock.catalog.repository.ShowRepository;
import com.seatlock.catalog.repository.ShowSpecifications;
import com.seatlock.catalog.repository.TheatreRepository;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read models for the admin UI only. Deliberately <b>not cached</b>: admins are few, the queries are small, and the
 * admin must see its own write at once (a cached count would tick the first-run checklist a TTL late).
 */
@Service
@Transactional(readOnly = true)
public class AdminService {

    /**
     * Ordered by start time, then id, so pages are stable even when two shows start together. Strings, not a typed
     * sort: see {@code MovieService.SEARCH_ORDER}.
     */
    private static final Sort SHOW_ORDER = Sort.by("startTime", "id");

    private final TheatreRepository theatres;
    private final ScreenRepository screens;
    private final SeatLayoutRepository layouts;
    private final MovieRepository movies;
    private final ShowRepository shows;
    private final ShowMapper mapper;
    private final CatalogTime time;

    public AdminService(TheatreRepository theatres, ScreenRepository screens, SeatLayoutRepository layouts,
            MovieRepository movies, ShowRepository shows, ShowMapper mapper, CatalogTime time) {
        this.theatres = theatres;
        this.screens = screens;
        this.layouts = layouts;
        this.movies = movies;
        this.shows = shows;
        this.mapper = mapper;
        this.time = time;
    }

    public AdminOverviewResponse overview() {
        // seat_layouts.screen_id is unique, so the number of layouts is the number of screens that have one
        return new AdminOverviewResponse(theatres.count(), screens.count(), layouts.count(), movies.count(),
                movies.countByPosterKeyIsNotNull(), shows.count(), shows.countByStartTimeAfter(time.now()));
    }

    /**
     * Shows matching every given filter, past ones included (the public showtimes only list upcoming shows).
     *
     * @param from first local date (catalog zone), inclusive, or null
     * @param to   last local date (catalog zone), inclusive, or null
     */
    public PageResponse<AdminShowResponse> shows(UUID movieId, UUID theatreId, UUID screenId, LocalDate from,
            LocalDate to, int page, int size) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new InvalidRequestException("invalid-period", "Invalid period", "from must not be after to.");
        }
        CatalogTime.Window window = time.between(from, to);
        // Movie, screen and theatre load lazily, in batches (hibernate.default_batch_fetch_size), not one per row
        return PageResponse.of(shows.findAll(
                        ShowSpecifications.adminFilter(movieId, theatreId, screenId, window.from(), window.until()),
                        PageRequest.of(page, size, SHOW_ORDER)),
                mapper::toAdminShow);
    }
}
