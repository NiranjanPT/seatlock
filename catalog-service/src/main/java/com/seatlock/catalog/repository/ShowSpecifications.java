package com.seatlock.catalog.repository;

import com.seatlock.catalog.domain.Show;
import jakarta.persistence.criteria.Predicate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.domain.Specification;

/**
 * The admin show list's optional filters as one JPA {@link Specification}: each filter adds a predicate only when it
 * is given, so there is a single query shape instead of one repository method per combination.
 */
public final class ShowSpecifications {

    private ShowSpecifications() {
    }

    /**
     * @param from  shows starting at or after this instant, or null
     * @param until shows starting before this instant, or null
     */
    public static Specification<Show> adminFilter(UUID movieId, UUID theatreId, UUID screenId, Instant from,
            Instant until) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (movieId != null) {
                predicates.add(cb.equal(root.get("movie").get("id"), movieId));
            }
            if (screenId != null) {
                predicates.add(cb.equal(root.get("screen").get("id"), screenId));
            }
            if (theatreId != null) {
                predicates.add(cb.equal(root.get("screen").get("theatre").get("id"), theatreId));
            }
            if (from != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("startTime"), from));
            }
            if (until != null) {
                predicates.add(cb.lessThan(root.get("startTime"), until));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
    }
}
