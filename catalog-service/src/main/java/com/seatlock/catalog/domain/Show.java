package com.seatlock.catalog.domain;

import com.seatlock.common.catalog.SeatCategory;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MapKeyColumn;
import jakarta.persistence.MapKeyEnumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.annotations.UuidGenerator;

/**
 * One screening of a movie on a screen. {@code endTime} is derived (start + movie duration) and stored, so the
 * database can enforce "no overlapping shows on a screen" with an exclusion constraint (V3__create_shows.sql).
 */
@Entity
@Table(name = "shows")
public class Show {

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "movie_id", nullable = false)
    private Movie movie;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "screen_id", nullable = false)
    private Screen screen;

    @Column(name = "start_time", nullable = false)
    private Instant startTime;

    @Column(name = "end_time", nullable = false)
    private Instant endTime;

    /** CategoryPrice rows (table show_prices): the ticket price of each seat category for this show, in INR. */
    @ElementCollection
    @CollectionTable(name = "show_prices", joinColumns = @JoinColumn(name = "show_id"))
    @MapKeyEnumerated(EnumType.STRING)
    @MapKeyColumn(name = "category", length = 20)
    @Column(name = "price", nullable = false, precision = 10, scale = 2)
    private Map<SeatCategory, BigDecimal> prices = new HashMap<>();

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private long version;

    /** For JPA only. */
    protected Show() {
    }

    public Show(Movie movie, Screen screen, Instant startTime, Map<SeatCategory, BigDecimal> prices) {
        apply(movie, screen, startTime, prices);
    }

    /** Replaces movie, screen, start time and prices; the end time follows from the movie's duration. */
    // Not final: LAZY associations make Hibernate hand out proxy subclasses of this entity, and a proxy cannot forward
    // a final method, so the change would land on the proxy and be lost (Sonar java:S8947, EntityProxyUpdateIT). The
    // constructor calls the private apply(...) instead, so it never calls an overridable method.
    public void reschedule(Movie movie, Screen screen, Instant startTime, Map<SeatCategory, BigDecimal> prices) {
        apply(movie, screen, startTime, prices);
    }

    private void apply(Movie movie, Screen screen, Instant startTime, Map<SeatCategory, BigDecimal> prices) {
        this.movie = movie;
        this.screen = screen;
        this.startTime = startTime;
        this.endTime = startTime.plusSeconds(movie.getDurationMinutes() * 60L);
        // Update the managed map in place: replacing the collection object makes Hibernate delete and re-insert it.
        // Prices are stored as NUMERIC(10,2); normalising the scale here makes 250 and 250.00 the same value in
        // every response, not only in the ones read back from the database.
        this.prices.clear();
        prices.forEach((category, price) -> this.prices.put(category, price.setScale(2, RoundingMode.HALF_UP)));
    }

    public UUID getId() {
        return id;
    }

    public Movie getMovie() {
        return movie;
    }

    public Screen getScreen() {
        return screen;
    }

    public Instant getStartTime() {
        return startTime;
    }

    public Instant getEndTime() {
        return endTime;
    }

    /** A sorted copy (SILVER, GOLD, RECLINER), so JSON output has a stable order. */
    public Map<SeatCategory, BigDecimal> getPrices() {
        Map<SeatCategory, BigDecimal> sorted = new EnumMap<>(SeatCategory.class);
        sorted.putAll(prices);
        return sorted;
    }
}
