package com.seatlock.catalog.repository;

import com.seatlock.catalog.domain.Movie;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;

/** Movies; the search uses {@link JpaSpecificationExecutor} with {@code MovieSpecifications}. */
public interface MovieRepository extends JpaRepository<Movie, UUID>, JpaSpecificationExecutor<Movie> {

    long countByPosterKeyIsNotNull();

    /** Every genre of any movie, once. Genres are stored normalised ({@code Genres}), so grouping by the value is enough. */
    @Query(value = "SELECT g FROM movies, unnest(genres) AS g GROUP BY g ORDER BY lower(g), g", nativeQuery = true)
    List<String> findDistinctGenres();

    /**
     * Every language of any movie, once ignoring case ("hindi" and "Hindi" are one filter value, as the search matches
     * ignoring case); {@code min} picks one spelling deterministically.
     */
    @Query(value = "SELECT min(language) FROM movies GROUP BY lower(language) ORDER BY lower(language)",
            nativeQuery = true)
    List<String> findDistinctLanguages();
}
