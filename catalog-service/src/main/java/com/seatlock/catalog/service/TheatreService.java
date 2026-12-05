package com.seatlock.catalog.service;

import com.seatlock.catalog.api.ShowMapper;
import com.seatlock.catalog.api.TheatreMapper;
import com.seatlock.catalog.api.dto.ScreenRequest;
import com.seatlock.catalog.api.dto.ScreenResponse;
import com.seatlock.catalog.api.dto.SeatLayoutRequest;
import com.seatlock.catalog.api.dto.SeatLayoutResponse;
import com.seatlock.catalog.api.dto.TheatreDetailsResponse;
import com.seatlock.catalog.api.dto.TheatreRequest;
import com.seatlock.catalog.api.dto.TheatreResponse;
import com.seatlock.catalog.config.CacheNames;
import com.seatlock.catalog.domain.Screen;
import com.seatlock.catalog.domain.Seat;
import com.seatlock.catalog.domain.SeatLayout;
import com.seatlock.catalog.domain.SeatLayoutBuilder;
import com.seatlock.catalog.domain.Theatre;
import com.seatlock.catalog.repository.ScreenRepository;
import com.seatlock.catalog.repository.SeatLayoutRepository;
import com.seatlock.catalog.repository.ShowRepository;
import com.seatlock.catalog.repository.TheatreRepository;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Theatres, their screens and the screens' seat layouts. Only edits of existing theatres and screens can make cached
 * reads stale: their names (and the theatre's city) are embedded in show details, showtimes and booking's seating
 * info, and the city decides which movies a {@code ?city=} search finds. Creating, deleting and re-laying-out need no
 * eviction, because deletes and layout changes are refused while shows exist, and only shows put theatres into cached
 * responses.
 */
@Service
@Transactional(readOnly = true)
public class TheatreService {

    private final TheatreRepository theatres;
    private final ScreenRepository screens;
    private final SeatLayoutRepository layouts;
    private final ShowRepository shows;
    private final TheatreMapper mapper;
    private final ShowMapper showMapper;

    public TheatreService(TheatreRepository theatres, ScreenRepository screens, SeatLayoutRepository layouts,
            ShowRepository shows, TheatreMapper mapper, ShowMapper showMapper) {
        this.theatres = theatres;
        this.screens = screens;
        this.layouts = layouts;
        this.shows = shows;
        this.mapper = mapper;
        this.showMapper = showMapper;
    }

    // ---------------------------------------------------------------- theatres

    /** All theatres, or those in one city (case-insensitive). */
    public List<TheatreResponse> list(String city) {
        List<Theatre> result = city == null
                ? theatres.findAllByOrderByCityAscNameAsc()
                : theatres.findByCityIgnoreCaseOrderByNameAsc(city);
        return result.stream().map(mapper::toResponse).toList();
    }

    public TheatreDetailsResponse get(UUID id) {
        return mapper.toDetails(findTheatre(id), screens.findByTheatreIdOrderByNameAsc(id));
    }

    @Transactional
    @CacheEvict(cacheNames = CacheNames.MOVIE_FILTERS, allEntries = true)
    public TheatreResponse create(TheatreRequest request) {
        Theatre theatre = new Theatre(request.name().trim(), request.city().trim(), request.address().trim());
        return mapper.toResponse(theatres.save(theatre));
    }

    @Transactional
    @CacheEvict(cacheNames = {CacheNames.SHOW, CacheNames.MOVIE_SHOWS, CacheNames.SHOW_SEATING, CacheNames.MOVIES,
            CacheNames.MOVIE_FILTERS}, allEntries = true)
    public TheatreResponse update(UUID id, TheatreRequest request) {
        Theatre theatre = findTheatre(id);
        theatre.update(request.name().trim(), request.city().trim(), request.address().trim());
        return mapper.toResponse(theatres.saveAndFlush(theatre));
    }

    @Transactional
    @CacheEvict(cacheNames = CacheNames.MOVIE_FILTERS, allEntries = true)
    public void delete(UUID id) {
        Theatre theatre = findTheatre(id);
        if (screens.existsByTheatreId(id)) {
            throw new ConflictException(ConflictException.Reason.RESOURCE_IN_USE,
                    "Theatre " + id + " has screens; delete them first.");
        }
        theatres.delete(theatre);
    }

    // ---------------------------------------------------------------- screens

    @Transactional
    public ScreenResponse addScreen(UUID theatreId, ScreenRequest request) {
        Theatre theatre = findTheatre(theatreId);
        String name = request.name().trim();
        requireUniqueName(theatreId, name);
        return mapper.toResponse(screens.save(new Screen(theatre, name)));
    }

    @Transactional
    @CacheEvict(cacheNames = {CacheNames.SHOW, CacheNames.MOVIE_SHOWS, CacheNames.SHOW_SEATING}, allEntries = true)
    public ScreenResponse renameScreen(UUID theatreId, UUID screenId, ScreenRequest request) {
        Screen screen = findScreen(theatreId, screenId);
        String name = request.name().trim();
        if (!screen.getName().equalsIgnoreCase(name)) {
            requireUniqueName(theatreId, name);
        }
        screen.rename(name);
        return mapper.toResponse(screens.saveAndFlush(screen));
    }

    @Transactional
    public void deleteScreen(UUID theatreId, UUID screenId) {
        Screen screen = findScreen(theatreId, screenId);
        if (shows.existsByScreenId(screenId)) {
            throw new ConflictException(ConflictException.Reason.RESOURCE_IN_USE,
                    "Screen " + screenId + " has shows; delete them first.");
        }
        screens.delete(screen); // the layout and its seats go with it (ON DELETE CASCADE)
    }

    // ---------------------------------------------------------------- seat layouts

    public SeatLayoutResponse getLayout(UUID theatreId, UUID screenId) {
        findScreen(theatreId, screenId);
        return layouts.findByScreenId(screenId)
                .map(showMapper::toLayoutResponse)
                .orElseThrow(() -> new ResourceNotFoundException("Seat layout of screen", screenId));
    }

    /**
     * Creates or replaces the screen's seat layout. Refused (409) once the screen has shows: booking-service keys
     * seat state by seat id, so changing seats under scheduled shows would orphan holds and bookings.
     */
    @Transactional
    public SeatLayoutResponse putLayout(UUID theatreId, UUID screenId, SeatLayoutRequest request) {
        findScreen(theatreId, screenId);
        // Lock the screen row so a show cannot be scheduled on it while the layout is being swapped
        Screen screen = screens.findByIdForUpdate(screenId)
                .orElseThrow(() -> new ResourceNotFoundException("Screen", screenId));
        if (shows.existsByScreenId(screenId)) {
            throw new ConflictException(ConflictException.Reason.LAYOUT_LOCKED,
                    "Screen " + screenId + " already has shows, so its seat layout can no longer change.");
        }

        List<Seat> seats = buildSeats(request);
        layouts.findByScreenId(screenId).ifPresent(old -> {
            layouts.delete(old);
            // Flush the delete now. Otherwise Hibernate would INSERT the new layout first (it orders inserts before
            // deletes) and hit the one-layout-per-screen unique constraint.
            layouts.flush();
        });
        SeatLayout layout = layouts.save(new SeatLayout(screen, request.rows(), request.cols(), seats));
        return showMapper.toLayoutResponse(layout);
    }

    private static List<Seat> buildSeats(SeatLayoutRequest request) {
        Set<Integer> aisles = request.aisleColumns() == null ? Set.of() : request.aisleColumns();
        Set<SeatLayoutBuilder.Cell> gaps = request.gaps() == null ? Set.of() : request.gaps().stream()
                .map(cell -> new SeatLayoutBuilder.Cell(cell.row(), cell.col()))
                .collect(Collectors.toSet());
        try {
            return SeatLayoutBuilder.build(request.rows(), request.cols(), request.rowCategories(), aisles, gaps);
        } catch (SeatLayoutBuilder.InvalidLayoutException e) {
            throw new InvalidRequestException("invalid-layout", "Invalid seat layout", e.getMessage());
        }
    }

    // ---------------------------------------------------------------- lookups

    Theatre findTheatre(UUID id) {
        return theatres.findById(id).orElseThrow(() -> new ResourceNotFoundException("Theatre", id));
    }

    Screen findScreen(UUID theatreId, UUID screenId) {
        return screens.findByIdAndTheatreId(screenId, theatreId)
                .orElseThrow(() -> new ResourceNotFoundException("Screen", screenId));
    }

    private void requireUniqueName(UUID theatreId, String name) {
        if (screens.existsByTheatreIdAndNameIgnoreCase(theatreId, name)) {
            throw new ConflictException(ConflictException.Reason.DUPLICATE_SCREEN,
                    "Theatre " + theatreId + " already has a screen named '" + name + "'.");
        }
    }
}
