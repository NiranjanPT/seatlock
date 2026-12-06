package com.seatlock.catalog.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;

/** A movie that shows can be scheduled for. Schema: V1__create_movies.sql. */
@Entity
@Table(name = "movies")
public class Movie {

    /** UUIDv7: time-ordered, so inserts append to the primary-key B-tree. */
    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(nullable = false, length = 200)
    private String title;

    @Column(columnDefinition = "text")
    private String description;

    @Column(nullable = false, length = 40)
    private String language;

    /**
     * Stored as a PostgreSQL {@code varchar(30)[]}: no join table, and the GIN index serves the genre filter.
     * varchar rather than text because Hibernate binds the filter value as {@code varchar[]}, and PostgreSQL has no
     * {@code text[] @> varchar[]} operator.
     */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false, columnDefinition = "varchar(30)[]")
    private List<String> genres = new ArrayList<>();

    @Column(name = "duration_minutes", nullable = false)
    private int durationMinutes;

    /** Censor certificate, e.g. U, UA, A. */
    @Column(length = 10)
    private String rating;

    /** Object key of the poster in the posters bucket; null until a poster upload is confirmed. */
    @Column(name = "poster_key", length = 300)
    private String posterKey;

    @Column(name = "release_date")
    private LocalDate releaseDate;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** Optimistic locking: two admins editing the same movie cannot silently overwrite each other. */
    @Version
    private long version;

    /** For JPA only. */
    protected Movie() {
    }

    public Movie(String title, String description, String language, List<String> genres, int durationMinutes,
            String rating, LocalDate releaseDate) {
        apply(title, description, language, genres, durationMinutes, rating, releaseDate);
    }

    /** Replaces every editable field (PUT semantics). The poster is managed separately. */
    // Not final: LAZY associations make Hibernate hand out proxy subclasses of this entity, and a proxy cannot forward
    // a final method, so the change would land on the proxy and be lost (Sonar java:S8947, EntityProxyUpdateIT). The
    // constructor calls the private apply(...) instead, so it never calls an overridable method.
    public void update(String title, String description, String language, List<String> genres,
            int durationMinutes, String rating, LocalDate releaseDate) {
        apply(title, description, language, genres, durationMinutes, rating, releaseDate);
    }

    private void apply(String title, String description, String language, List<String> genres,
            int durationMinutes, String rating, LocalDate releaseDate) {
        this.title = title;
        this.description = description;
        this.language = language;
        this.genres = new ArrayList<>(genres);
        this.durationMinutes = durationMinutes;
        this.rating = rating;
        this.releaseDate = releaseDate;
    }

    public void setPosterKey(String posterKey) {
        this.posterKey = posterKey;
    }

    public UUID getId() {
        return id;
    }

    public String getTitle() {
        return title;
    }

    public String getDescription() {
        return description;
    }

    public String getLanguage() {
        return language;
    }

    public List<String> getGenres() {
        return List.copyOf(genres);
    }

    public int getDurationMinutes() {
        return durationMinutes;
    }

    public String getRating() {
        return rating;
    }

    public String getPosterKey() {
        return posterKey;
    }

    public LocalDate getReleaseDate() {
        return releaseDate;
    }
}
