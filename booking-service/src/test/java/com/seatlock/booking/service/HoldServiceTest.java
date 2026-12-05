package com.seatlock.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.seatlock.booking.client.CatalogClient;
import com.seatlock.booking.config.BookingProperties;
import com.seatlock.booking.domain.HoldStatus;
import com.seatlock.booking.domain.SeatEventType;
import com.seatlock.booking.domain.SeatHold;
import com.seatlock.booking.domain.SeatStatusChanged;
import com.seatlock.booking.repository.SeatHoldRepository;
import com.seatlock.booking.repository.ShowSeatRepository;
import com.seatlock.common.catalog.SeatCategory;
import com.seatlock.common.catalog.SeatInfo;
import com.seatlock.common.catalog.ShowSeatingInfo;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

/** The hold rules and the order of the two locking layers, with Redis and the database mocked. */
class HoldServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-04T10:00:00Z");
    private static final Duration TTL = Duration.ofMinutes(5);

    private final CatalogClient catalog = mock(CatalogClient.class);
    private final ShowSeatInitializer seatInitializer = mock(ShowSeatInitializer.class);
    private final SeatHoldRepository holds = mock(SeatHoldRepository.class);
    private final ShowSeatRepository showSeats = mock(ShowSeatRepository.class);
    private final SeatLocks locks = mock(SeatLocks.class);
    private final HoldCloser closer = mock(HoldCloser.class);
    private final TransactionTemplate transaction = mock(TransactionTemplate.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private HoldService service;
    private final UUID userId = UUID.randomUUID();
    private ShowSeatingInfo show;

    @BeforeEach
    void setUp() {
        BookingProperties properties = new BookingProperties(TTL, 3,
                new BookingProperties.Sweeper(true, Duration.ofSeconds(10), 100), Duration.ofHours(2));
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        HoldMetrics metrics = new HoldMetrics(registry, holds, clock);
        service = new HoldService(catalog, mock(ShowSnapshotRecorder.class), seatInitializer, holds, showSeats, locks,
                closer, transaction, properties, metrics, events, clock);

        show = new ShowSeatingInfo(UUID.randomUUID(), UUID.randomUUID(), "Orbit", UUID.randomUUID(), "Garden City",
                "Bengaluru", UUID.randomUUID(), "Screen 1",
                NOW.plus(Duration.ofDays(1)), NOW.plus(Duration.ofDays(1)).plus(Duration.ofHours(2)),
                List.of(seat("A1", SeatCategory.SILVER), seat("A2", SeatCategory.SILVER),
                        seat("B1", SeatCategory.GOLD), seat("B2", SeatCategory.GOLD)),
                Map.of(SeatCategory.SILVER, new BigDecimal("150.00"), SeatCategory.GOLD, new BigDecimal("250.00")));
        when(catalog.getSeating(show.showId())).thenReturn(show);
        when(holds.findByUserIdAndShowIdAndStatus(any(), any(), any())).thenReturn(Optional.empty());
        when(transaction.execute(any())).thenAnswer(call ->
                call.<TransactionCallback<?>>getArgument(0).doInTransaction(null));
        when(holds.save(any(SeatHold.class))).thenAnswer(call -> call.getArgument(0));
    }

    private static SeatInfo seat(String id, SeatCategory category) {
        return new SeatInfo(id, id.substring(0, 1), Integer.parseInt(id.substring(1)), 1, 1, category);
    }

    @Test
    void holdsFreeSeatsInLayoutOrderWithTheirTotalPrice() {
        when(locks.acquireAll(eq(show.showId()), anyList(), any(), eq(TTL))).thenReturn(List.of());
        when(showSeats.holdSeats(eq(show.showId()), anyList(), any(), eq(userId), any(), eq(NOW))).thenReturn(2);

        SeatHold hold = service.hold(userId, show.showId(), List.of("B1", "A1"));

        assertThat(hold.getSeatIds()).containsExactly("A1", "B1");
        assertThat(hold.getAmount()).isEqualByComparingTo("400.00");
        assertThat(hold.getStatus()).isEqualTo(HoldStatus.ACTIVE);
        assertThat(hold.getExpiresAt()).isEqualTo(NOW.plus(TTL));
        // The Redis lock value is the hold's id
        verify(locks).acquireAll(show.showId(), List.of("A1", "B1"), hold.getId(), TTL);
        verify(seatInitializer).ensureSeats(show);
        // The live update, published inside the transaction (sent after commit by SeatEventPublisher)
        ArgumentCaptor<SeatStatusChanged> event = ArgumentCaptor.forClass(SeatStatusChanged.class);
        verify(events).publishEvent(event.capture());
        assertThat(event.getValue()).satisfies(e -> {
            assertThat(e.type()).isEqualTo(SeatEventType.HELD);
            assertThat(e.showId()).isEqualTo(show.showId());
            assertThat(e.seatIds()).containsExactly("A1", "B1");
            assertThat(e.holdId()).isEqualTo(hold.getId());
            assertThat(e.heldUntil()).isEqualTo(NOW.plus(TTL));
            assertThat(e.occurredAt()).isEqualTo(NOW);
        });
    }

    @Test
    void aSeatLockedInRedisIsRejectedWithoutTouchingTheDatabase() {
        when(locks.acquireAll(any(), anyList(), any(), any())).thenReturn(List.of("A2"));

        assertThatThrownBy(() -> service.hold(userId, show.showId(), List.of("A1", "A2")))
                .isInstanceOfSatisfying(SeatsUnavailableException.class,
                        e -> assertThat(e.seatIds()).containsExactly("A2"));
        verifyNoInteractions(transaction, events);
        verify(holds, never()).save(any());
        assertThat(counter("seatlock.hold.requests", "outcome", "seats_unavailable")).isEqualTo(1);
    }

    @Test
    void whenTheDatabaseRefusesASeatTheRedisLocksAreGivenBack() {
        when(locks.acquireAll(any(), anyList(), any(), any())).thenReturn(List.of());
        when(showSeats.holdSeats(any(), anyList(), any(), any(), any(), any())).thenReturn(1);   // asked for 2

        assertThatThrownBy(() -> service.hold(userId, show.showId(), List.of("A1", "A2")))
                .isInstanceOf(SeatsUnavailableException.class);

        ArgumentCaptor<UUID> lockedFor = ArgumentCaptor.forClass(UUID.class);
        verify(locks).acquireAll(any(), anyList(), lockedFor.capture(), any());
        verify(locks).releaseQuietly(show.showId(), List.of("A1", "A2"), lockedFor.getValue());
        // Thrown before anything is announced (and the rollback would discard an announcement anyway)
        verifyNoInteractions(events);
    }

    @Test
    void whenRedisIsDownTheDatabaseAloneDecides() {
        when(locks.acquireAll(any(), anyList(), any(), any()))
                .thenThrow(new RedisConnectionFailureException("Connection refused"));
        when(showSeats.holdSeats(any(), anyList(), any(), any(), any(), any())).thenReturn(1);

        SeatHold hold = service.hold(userId, show.showId(), List.of("A1"));

        assertThat(hold.getSeatIds()).containsExactly("A1");
        assertThat(counter("seatlock.hold.redis.fallbacks")).isEqualTo(1);
        assertThat(counter("seatlock.hold.requests", "outcome", "held")).isEqualTo(1);
    }

    @Test
    void anUnexpiredHoldOfTheSameUserBlocksASecondOne() {
        SeatHold existing = new SeatHold(UUID.randomUUID(), userId, show.showId(), List.of("A1"), BigDecimal.TEN,
                NOW.plusSeconds(60));
        when(holds.findByUserIdAndShowIdAndStatus(userId, show.showId(), HoldStatus.ACTIVE))
                .thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.hold(userId, show.showId(), List.of("A2")))
                .isInstanceOfSatisfying(ActiveHoldExistsException.class,
                        e -> assertThat(e.holdId()).isEqualTo(existing.getId()));
        verifyNoInteractions(locks);
    }

    @Test
    void anExpiredHoldOfTheSameUserIsClosedFirst() {
        SeatHold stale = new SeatHold(UUID.randomUUID(), userId, show.showId(), List.of("A1"), BigDecimal.TEN,
                NOW.minusSeconds(1));
        when(holds.findByUserIdAndShowIdAndStatus(userId, show.showId(), HoldStatus.ACTIVE))
                .thenReturn(Optional.of(stale));
        when(locks.acquireAll(any(), anyList(), any(), any())).thenReturn(List.of());
        when(showSeats.holdSeats(any(), anyList(), any(), any(), any(), any())).thenReturn(1);

        service.hold(userId, show.showId(), List.of("A1"));

        verify(closer).expire(stale.getId());
    }

    @Test
    void requestRulesAreCheckedBeforeAnyLocking() {
        assertThatThrownBy(() -> service.hold(userId, show.showId(), List.of("A1", "A1")))
                .isInstanceOf(InvalidSeatsException.class).hasMessageContaining("only once");
        assertThatThrownBy(() -> service.hold(userId, show.showId(), List.of("A1", "A2", "B1", "B2")))
                .isInstanceOf(InvalidSeatsException.class).hasMessageContaining("At most 3");
        assertThatThrownBy(() -> service.hold(userId, show.showId(), List.of("A1", "Z9", "C3")))
                .isInstanceOf(InvalidSeatsException.class).hasMessageContaining("C3, Z9");
        verifyNoInteractions(locks);
    }

    @Test
    void aShowThatHasStartedCannotBeHeld() {
        ShowSeatingInfo started = new ShowSeatingInfo(UUID.randomUUID(), show.movieId(), show.movieTitle(),
                show.theatreId(), show.theatreName(), show.city(), show.screenId(), show.screenName(), NOW,
                NOW.plus(Duration.ofHours(2)), show.seats(), show.prices());
        when(catalog.getSeating(started.showId())).thenReturn(started);

        assertThatThrownBy(() -> service.hold(userId, started.showId(), List.of("A1")))
                .isInstanceOf(ShowStartedException.class);
        verifyNoInteractions(locks);
    }

    @Test
    void releasingSomeoneElsesHoldIsForbidden() {
        SeatHold theirs = new SeatHold(UUID.randomUUID(), UUID.randomUUID(), show.showId(), List.of("A1"),
                BigDecimal.TEN, NOW.plusSeconds(60));
        when(holds.findById(theirs.getId())).thenReturn(Optional.of(theirs));

        assertThatThrownBy(() -> service.release(userId, show.showId(), theirs.getId()))
                .isInstanceOf(NotHoldOwnerException.class);
        assertThatThrownBy(() -> service.release(userId, UUID.randomUUID(), theirs.getId()))
                .isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(closer);
    }

    private double counter(String name, String... tags) {
        return registry.get(name).tags(tags).counter().count();
    }
}
