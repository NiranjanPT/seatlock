package com.seatlock.catalog.repository;

import com.seatlock.catalog.domain.Movie;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

/** Movies; the search uses {@link JpaSpecificationExecutor} with {@code MovieSpecifications}. */
public interface MovieRepository extends JpaRepository<Movie, UUID>, JpaSpecificationExecutor<Movie> {
}
