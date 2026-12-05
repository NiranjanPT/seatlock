package com.seatlock.booking.service;

import com.seatlock.booking.api.dto.DailyRevenue;
import com.seatlock.booking.api.dto.MovieRevenue;
import com.seatlock.booking.api.dto.ShowOccupancy;
import com.seatlock.booking.config.AnalyticsProperties;
import com.seatlock.booking.repository.AnalyticsRepository;
import com.seatlock.booking.repository.AnalyticsRepository.DayRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** Admin analytics: revenue per day and per movie (confirmed bookings), occupancy per show. */
@Service
public class AnalyticsService {

    /** Default period: the last 30 days, today included. */
    static final int DEFAULT_DAYS = 30;
    /** Longest period one request may ask for. */
    static final int MAX_DAYS = 366;

    private final AnalyticsRepository repository;
    private final ZoneId zone;
    private final Clock clock;

    public AnalyticsService(AnalyticsRepository repository, AnalyticsProperties properties, Clock clock) {
        this.repository = repository;
        this.zone = properties.zone();
        this.clock = clock;
    }

    /** A period of whole days, both ends inclusive, in the analytics zone. */
    public record Period(LocalDate from, LocalDate to) {
    }

    public Period period(LocalDate from, LocalDate to) {
        LocalDate end = to != null ? to : LocalDate.now(clock.withZone(zone));
        LocalDate start = from != null ? from : end.minusDays(DEFAULT_DAYS - 1);
        if (start.isAfter(end)) {
            throw new InvalidDateRangeException("from must not be after to");
        }
        if (ChronoUnit.DAYS.between(start, end) + 1 > MAX_DAYS) {
            throw new InvalidDateRangeException("The period may be at most " + MAX_DAYS + " days");
        }
        return new Period(start, end);
    }

    /** Every day of the period, with zeros for days without bookings (so a chart has no gaps). */
    public List<DailyRevenue> revenueByDay(Period period) {
        Map<LocalDate, DayRow> byDay = repository.revenueByDay(start(period), end(period), zone).stream()
                .collect(Collectors.toMap(DayRow::date, Function.identity()));
        List<DailyRevenue> days = new ArrayList<>();
        for (LocalDate day = period.from(); !day.isAfter(period.to()); day = day.plusDays(1)) {
            DayRow row = byDay.get(day);
            days.add(row == null
                    ? new DailyRevenue(day, 0, 0, BigDecimal.ZERO.setScale(2))
                    : new DailyRevenue(day, row.bookings(), row.seats(), row.revenue()));
        }
        return days;
    }

    public List<MovieRevenue> revenueByMovie(Period period) {
        return repository.revenueByMovie(start(period), end(period));
    }

    /**
     * Occupancy per show, most recent start first.
     *
     * @param period shows starting on these days (analytics zone), or null for the latest {@code limit} shows
     */
    public List<ShowOccupancy> occupancy(UUID showId, Period period, int limit) {
        return period == null
                ? repository.occupancy(showId, null, null, limit)
                : repository.occupancy(showId, start(period), end(period), limit);
    }

    private Instant start(Period period) {
        return period.from().atStartOfDay(zone).toInstant();
    }

    /** Exclusive: the start of the day after {@code to}. */
    private Instant end(Period period) {
        return period.to().plusDays(1).atStartOfDay(zone).toInstant();
    }
}
