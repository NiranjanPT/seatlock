package com.seatlock.catalog.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.seatlock.catalog.api.ShowMapper;
import com.seatlock.catalog.api.TheatreMapper;
import com.seatlock.catalog.api.dto.ConflictingShow;
import com.seatlock.catalog.api.dto.ShowRequest;
import com.seatlock.catalog.config.CatalogProperties;
import com.seatlock.catalog.domain.Movie;
import com.seatlock.catalog.domain.Screen;
import com.seatlock.catalog.domain.Seat;
import com.seatlock.catalog.domain.SeatLayout;
import com.seatlock.catalog.domain.Show;
import com.seatlock.catalog.domain.Theatre;
import com.seatlock.catalog.repository.MovieRepository;
import com.seatlock.catalog.repository.ScreenRepository;
import com.seatlock.catalog.repository.SeatLayoutRepository;
import com.seatlock.catalog.repository.ShowRepository;
import com.seatlock.common.catalog.SeatCategory;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

/** The scheduling rules of {@link ShowService}, with the repositories mocked. */
@ExtendWith(MockitoExtension.class)
class ShowServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-04T06:00:00Z");
    private static final Instant START = Instant.parse("2026-12-06T04:30:00Z");

    @Mock
    private ShowRepository shows;
    @Mock
    private MovieRepository movies;
    @Mock
    private ScreenRepository screens;
    @Mock
    private SeatLayoutRepository layouts;
    @Mock
    private ShowMapper mapper;
    @Mock
    private TheatreMapper theatreMapper;

    private ShowService service;
    private Movie movie;
    private Screen screen;
    private SeatLayout layout;

    @BeforeEach
    void setUp() {
        CatalogTime time = new CatalogTime(Clock.fixed(NOW, ZoneOffset.UTC),
                new CatalogProperties(ZoneId.of("Asia/Kolkata")));
        service = new ShowService(shows, movies, screens, layouts, mapper, theatreMapper, time);

        movie = new Movie("Test", null, "English", List.of("Drama"), 150, "U", LocalDate.of(2026, 1, 1));
        ReflectionTestUtils.setField(movie, "id", UUID.randomUUID());
        screen = new Screen(new Theatre("T", "Pune", "Addr"), "Audi 1");
        ReflectionTestUtils.setField(screen, "id", UUID.randomUUID());
        layout = new SeatLayout(screen, 2, 2, List.of(
                new Seat("A", 1, 1, 1, SeatCategory.SILVER), new Seat("A", 2, 1, 2, SeatCategory.SILVER),
                new Seat("B", 1, 2, 1, SeatCategory.RECLINER), new Seat("B", 2, 2, 2, SeatCategory.RECLINER)));

        // lenient: the update/delete guards below reject a request before the movie or screen is loaded
        lenient().when(movies.findById(movie.getId())).thenReturn(Optional.of(movie));
        lenient().when(screens.findByIdForUpdate(screen.getId())).thenReturn(Optional.of(screen));
    }

    private ShowRequest request(Map<SeatCategory, BigDecimal> prices) {
        return new ShowRequest(movie.getId(), screen.getId(), START, prices);
    }

    private static Map<SeatCategory, BigDecimal> silverAndRecliner() {
        return Map.of(SeatCategory.SILVER, BigDecimal.TEN, SeatCategory.RECLINER, BigDecimal.TWO);
    }

    @Test
    void savesTheShowWithAnEndTimeFromTheMovieDuration() {
        when(layouts.findByScreenId(screen.getId())).thenReturn(Optional.of(layout));
        when(shows.saveAndFlush(any(Show.class))).thenAnswer(invocation -> invocation.getArgument(0));

        service.create(request(silverAndRecliner()));

        ArgumentCaptor<Show> saved = ArgumentCaptor.forClass(Show.class);
        verify(shows).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getStartTime()).isEqualTo(START);
        assertThat(saved.getValue().getEndTime()).isEqualTo(START.plusSeconds(150 * 60));
        assertThat(saved.getValue().getPrices()).containsOnlyKeys(SeatCategory.SILVER, SeatCategory.RECLINER);
        // Stored with two decimals, as in the NUMERIC(10,2) column (BigDecimal.equals compares the scale too)
        assertThat(saved.getValue().getPrices().get(SeatCategory.SILVER)).isEqualTo(new BigDecimal("10.00"));
    }

    @Test
    void screenWithoutLayoutIsRejected() {
        when(layouts.findByScreenId(screen.getId())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(request(silverAndRecliner())))
                .isInstanceOf(InvalidRequestException.class)
                .extracting("slug").isEqualTo("screen-without-layout");
        verify(shows, never()).saveAndFlush(any());
    }

    @Test
    void everyCategoryOfTheLayoutNeedsAPrice() {
        when(layouts.findByScreenId(screen.getId())).thenReturn(Optional.of(layout));

        assertThatThrownBy(() -> service.create(request(Map.of(SeatCategory.SILVER, BigDecimal.TEN))))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("RECLINER")
                .extracting("slug").isEqualTo("missing-prices");
        verify(shows, never()).saveAndFlush(any());
    }

    @Test
    void overlappingShowIsAConflictThatNamesTheShowInTheWay() {
        when(layouts.findByScreenId(screen.getId())).thenReturn(Optional.of(layout));
        Show clash = new Show(movie, screen, START.plusSeconds(1800), silverAndRecliner());
        ReflectionTestUtils.setField(clash, "id", UUID.randomUUID());
        when(shows.findOverlapping(eq(screen.getId()), eq(START), any(), any())).thenReturn(List.of(clash));

        assertThatThrownBy(() -> service.create(request(silverAndRecliner())))
                .isInstanceOfSatisfying(ConflictException.class, e -> {
                    assertThat(e.reason()).isEqualTo(ConflictException.Reason.SHOW_OVERLAP);
                    assertThat(e.properties()).containsEntry("conflictingShow", new ConflictingShow(clash.getId(),
                            clash.getMovie().getTitle(), clash.getStartTime(), clash.getEndTime()));
                });
        verify(shows, never()).saveAndFlush(any());
    }

    @Test
    void exclusionConstraintViolationBecomesTheSameConflict() {
        when(layouts.findByScreenId(screen.getId())).thenReturn(Optional.of(layout));
        when(shows.saveAndFlush(any(Show.class))).thenThrow(new DataIntegrityViolationException(
                "could not execute statement", new RuntimeException(
                        "ERROR: conflicting key value violates exclusion constraint \"ex_shows_screen_overlap\"")));

        // Lost the race: the database knows there is an overlap, but not which show it is
        assertThatThrownBy(() -> service.create(request(silverAndRecliner())))
                .isInstanceOfSatisfying(ConflictException.class, e -> {
                    assertThat(e.reason()).isEqualTo(ConflictException.Reason.SHOW_OVERLAP);
                    assertThat(e.properties()).isEmpty();
                });
    }

    @Test
    void otherIntegrityViolationsAreNotDisguised() {
        when(layouts.findByScreenId(screen.getId())).thenReturn(Optional.of(layout));
        DataIntegrityViolationException other = new DataIntegrityViolationException("fk_violation");
        when(shows.saveAndFlush(any(Show.class))).thenThrow(other);

        assertThatThrownBy(() -> service.create(request(silverAndRecliner()))).isSameAs(other);
    }
    @Test
    void anExistingShowKeepsItsScreen() {
        Show existing = existingShow(START);
        UUID otherScreen = UUID.randomUUID();

        assertThatThrownBy(() -> service.update(existing.getId(),
                new ShowRequest(movie.getId(), otherScreen, START, silverAndRecliner())))
                .isInstanceOf(ConflictException.class)
                .extracting("reason").isEqualTo(ConflictException.Reason.SHOW_LOCKED);
        verify(shows, never()).saveAndFlush(any());
    }

    @Test
    void anExistingShowKeepsItsMovie() {
        Show existing = existingShow(START);

        assertThatThrownBy(() -> service.update(existing.getId(),
                new ShowRequest(UUID.randomUUID(), screen.getId(), START, silverAndRecliner())))
                .isInstanceOf(ConflictException.class)
                .extracting("reason").isEqualTo(ConflictException.Reason.SHOW_LOCKED);
        verify(shows, never()).saveAndFlush(any());
    }

    @Test
    void startTimeAndPricesOfAnUpcomingShowCanChange() {
        Show existing = existingShow(START);
        when(layouts.findByScreenId(screen.getId())).thenReturn(Optional.of(layout));
        when(shows.saveAndFlush(existing)).thenReturn(existing);
        Instant later = START.plusSeconds(3600);

        service.update(existing.getId(), new ShowRequest(movie.getId(), screen.getId(), later, silverAndRecliner()));

        assertThat(existing.getStartTime()).isEqualTo(later);
        assertThat(existing.getEndTime()).isEqualTo(later.plusSeconds(150 * 60));
    }

    @Test
    void aShowThatHasStartedCannotBeRescheduled() {
        Show started = existingShow(NOW.minusSeconds(60));

        assertThatThrownBy(() -> service.update(started.getId(), request(silverAndRecliner())))
                .isInstanceOf(ConflictException.class)
                .extracting("reason").isEqualTo(ConflictException.Reason.SHOW_STARTED);
        verify(shows, never()).saveAndFlush(any());
    }

    @Test
    void aShowThatHasStartedCannotBeDeleted() {
        Show started = existingShow(NOW);

        assertThatThrownBy(() -> service.delete(started.getId()))
                .isInstanceOf(ConflictException.class)
                .extracting("reason").isEqualTo(ConflictException.Reason.SHOW_STARTED);
        verify(shows, never()).delete(any(Show.class));
    }

    @Test
    void anUpcomingShowCanBeDeleted() {
        Show upcoming = existingShow(START);

        service.delete(upcoming.getId());

        verify(shows).delete(upcoming);
    }

    /** A saved show of {@link #movie} on {@link #screen}, returned by {@code shows.findById}. */
    private Show existingShow(Instant start) {
        Show show = new Show(movie, screen, start, silverAndRecliner());
        ReflectionTestUtils.setField(show, "id", UUID.randomUUID());
        when(shows.findById(show.getId())).thenReturn(Optional.of(show));
        return show;
    }
}
