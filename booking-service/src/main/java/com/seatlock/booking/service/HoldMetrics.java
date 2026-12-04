package com.seatlock.booking.service;

import com.seatlock.booking.domain.HoldStatus;
import com.seatlock.booking.repository.SeatHoldRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Seat-hold metrics, scraped by Prometheus from {@code /actuator/prometheus}:
 * <ul>
 *   <li>{@code seatlock_seat_holds_active}: holds that are ACTIVE and not yet expired. Read from PostgreSQL at scrape
 *       time (a count over a small partial index), so it is the true global number: right after a restart, and the
 *       same on every replica. In Grafana use {@code max()}, not {@code sum()}, across replicas.</li>
 *   <li>{@code seatlock_hold_requests_total{outcome}}: what happened to each hold request (held, seats_unavailable,
 *       active_hold_exists, rejected, error). A rising seats_unavailable share means contention.</li>
 *   <li>{@code seatlock_holds_closed_total{reason}}: holds released by users vs expired.</li>
 *   <li>{@code seatlock_hold_redis_fallbacks_total}: holds made with the database guard only because Redis was down.
 *       Anything above zero deserves an alert.</li>
 * </ul>
 */
@Component
public class HoldMetrics {

    /** How a hold request ended. */
    public enum Outcome {
        HELD, SEATS_UNAVAILABLE, ACTIVE_HOLD_EXISTS, REJECTED, ERROR;

        String tag() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private final MeterRegistry registry;

    public HoldMetrics(MeterRegistry registry, SeatHoldRepository holds, Clock clock) {
        this.registry = registry;
        Gauge.builder("seatlock.seat.holds.active",
                        () -> holds.countByStatusAndExpiresAtAfter(HoldStatus.ACTIVE, clock.instant()))
                .description("Seat holds that are active and not yet expired (all replicas, from the database)")
                .register(registry);
        // Register every series up front, so dashboards show 0 instead of "no data" before the first event
        for (Outcome outcome : Outcome.values()) {
            requests(outcome);
        }
        closed(HoldStatus.RELEASED);
        closed(HoldStatus.EXPIRED);
        redisFallbacks();
    }

    public void holdRequest(Outcome outcome) {
        requests(outcome).increment();
    }

    /** A hold ended as RELEASED or EXPIRED. */
    public void holdClosed(HoldStatus reason) {
        closed(reason).increment();
    }

    public void redisFallback() {
        redisFallbacks().increment();
    }

    private Counter requests(Outcome outcome) {
        return Counter.builder("seatlock.hold.requests")
                .description("Seat hold requests by outcome")
                .tag("outcome", outcome.tag())
                .register(registry);
    }

    private Counter closed(HoldStatus reason) {
        return Counter.builder("seatlock.holds.closed")
                .description("Seat holds that ended, by reason")
                .tag("reason", reason.name().toLowerCase(Locale.ROOT))
                .register(registry);
    }

    private Counter redisFallbacks() {
        return Counter.builder("seatlock.hold.redis.fallbacks")
                .description("Holds placed with the database guard only, because Redis was unavailable")
                .register(registry);
    }
}
