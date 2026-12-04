package com.seatlock.catalog.service;

import com.seatlock.catalog.config.CatalogProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.stereotype.Component;

/**
 * Turns a calendar date into an instant window. "Shows on 10 Dec" means 10 Dec in the cinemas' time zone
 * ({@code seatlock.catalog.time-zone}, Asia/Kolkata), not in UTC: a 00:30 IST show is on the 10th even though it is
 * still the 9th in UTC. Times are stored as UTC instants ({@code timestamptz}); only this class knows the zone.
 */
@Component
public class CatalogTime {

    /** Half-open {@code [from, until)}; {@code until} may be null for "no upper bound". */
    public record Window(Instant from, Instant until) {
    }

    private final Clock clock;
    private final ZoneId zone;

    public CatalogTime(Clock clock, CatalogProperties properties) {
        this.clock = clock;
        this.zone = properties.timeZone();
    }

    public Instant now() {
        return clock.instant();
    }

    public LocalDate today() {
        return LocalDate.now(clock.withZone(zone));
    }

    /** The rest of {@code date} from now on: shows that already started are no longer bookable. */
    public Window upcomingOn(LocalDate date) {
        Instant startOfDay = date.atStartOfDay(zone).toInstant();
        Instant now = now();
        Instant from = startOfDay.isAfter(now) ? startOfDay : now;
        return new Window(from, date.plusDays(1).atStartOfDay(zone).toInstant());
    }
}
