package com.seatlock.catalog.repository;

import com.seatlock.catalog.domain.Genres;
import com.seatlock.catalog.domain.Movie;
import com.seatlock.catalog.domain.Screen;
import com.seatlock.catalog.domain.Show;
import com.seatlock.catalog.domain.Theatre;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.springframework.data.jpa.domain.Specification;

/**
 * Builds the movie search query from optional filters. Only the filters that are present become predicates, so one
 * method serves every combination without string-concatenated JPQL (and without SQL injection risk).
 */
public final class MovieSpecifications {

    private MovieSpecifications() {
    }

    /**
     * @param titleQuery  case-insensitive substring of the title
     * @param language    exact language, case-insensitive
     * @param genre       one genre the movie must have (normalised with {@link Genres#normalise(String)})
     * @param city        the movie must have a show in a theatre of this city (case-insensitive)
     * @param showsFrom   with {@code showsUntil}: the movie must have a show starting in
     *                    {@code [showsFrom, showsUntil)}; either bound may be null (unbounded)
     * @param showsUntil  exclusive upper bound, or null
     */
    public static Specification<Movie> search(String titleQuery, String language, String genre, String city,
            Instant showsFrom, Instant showsUntil) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (titleQuery != null) {
                predicates.add(cb.like(cb.lower(root.get("title")), "%" + escapeLike(titleQuery) + "%", '\\'));
            }
            if (language != null) {
                predicates.add(cb.equal(cb.lower(root.get("language")), language.toLowerCase(Locale.ROOT)));
            }
            if (genre != null) {
                // genres is a varchar[] column: rendered as "genres @> ARRAY[?]", which the GIN index serves
                HibernateCriteriaBuilder hcb = (HibernateCriteriaBuilder) cb;
                predicates.add(hcb.collectionContains(root.get("genres"), Genres.normalise(genre)));
            }
            if (city != null || showsFrom != null) {
                predicates.add(cb.exists(showSubquery(root, query, cb, city, showsFrom, showsUntil)));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
    }

    /** EXISTS (a show of this movie, in the city if given, starting in the time window if given). */
    private static Subquery<Integer> showSubquery(Root<Movie> movie, CriteriaQuery<?> query,
            CriteriaBuilder cb, String city, Instant from, Instant until) {
        Subquery<Integer> subquery = query.subquery(Integer.class);
        Root<Show> show = subquery.from(Show.class);
        List<Predicate> predicates = new ArrayList<>();
        predicates.add(cb.equal(show.get("movie"), movie));
        if (from != null) {
            predicates.add(cb.greaterThanOrEqualTo(show.get("startTime"), from));
        }
        if (until != null) {
            predicates.add(cb.lessThan(show.get("startTime"), until));
        }
        if (city != null) {
            Join<Show, Screen> screen = show.join("screen");
            Join<Screen, Theatre> theatre = screen.join("theatre");
            predicates.add(cb.equal(cb.lower(theatre.get("city")), city.toLowerCase(Locale.ROOT)));
        }
        return subquery.select(cb.literal(1)).where(predicates.toArray(Predicate[]::new));
    }

    /** Makes {@code %} and {@code _} in user input match literally instead of acting as LIKE wildcards. */
    static String escapeLike(String value) {
        return value.toLowerCase(Locale.ROOT)
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }
}
