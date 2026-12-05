package com.seatlock.catalog.repository;

import com.seatlock.catalog.domain.Show;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Shows; the admin list filters with {@link JpaSpecificationExecutor} and {@code ShowSpecifications}. */
public interface ShowRepository extends JpaRepository<Show, UUID>, JpaSpecificationExecutor<Show> {

    boolean existsByMovieId(UUID movieId);

    boolean existsByScreenId(UUID screenId);

    long countByStartTimeAfter(Instant instant);

    /**
     * The other shows on this screen whose {@code [start, end)} range overlaps the given one, earliest first. Two ranges
     * overlap exactly when each starts before the other ends. {@code excludeId} skips the show being rescheduled. The
     * movie is fetched too: the 409 names the conflicting show, so the admin sees what is in the way.
     */
    @Query("""
            select s from Show s join fetch s.movie
            where s.screen.id = :screenId and s.id <> :excludeId
              and s.startTime < :end and s.endTime > :start
            order by s.startTime""")
    List<Show> findOverlapping(@Param("screenId") UUID screenId, @Param("start") Instant start,
            @Param("end") Instant end, @Param("excludeId") UUID excludeId);

    /** A show with everything the details page needs, in one query (prices load by batch fetch). */
    @Query("""
            select s from Show s join fetch s.movie join fetch s.screen sc join fetch sc.theatre
            where s.id = :id""")
    Optional<Show> findDetailedById(@Param("id") UUID id);

    /** Shows of a movie starting in {@code [from, to)}, in every city, ordered for grouping by theatre. */
    @Query("""
            select s from Show s join fetch s.screen sc join fetch sc.theatre t
            where s.movie.id = :movieId and s.startTime >= :from and s.startTime < :to
            order by t.city, t.name, s.startTime, sc.name""")
    List<Show> findForMovie(@Param("movieId") UUID movieId, @Param("from") Instant from, @Param("to") Instant to);

    /** As {@link #findForMovie}, limited to one city (case-insensitive). */
    @Query("""
            select s from Show s join fetch s.screen sc join fetch sc.theatre t
            where s.movie.id = :movieId and s.startTime >= :from and s.startTime < :to
              and lower(t.city) = lower(:city)
            order by t.name, s.startTime, sc.name""")
    List<Show> findForMovieInCity(@Param("movieId") UUID movieId, @Param("city") String city,
            @Param("from") Instant from, @Param("to") Instant to);
}
