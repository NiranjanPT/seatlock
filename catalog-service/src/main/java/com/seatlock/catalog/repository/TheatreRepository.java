package com.seatlock.catalog.repository;

import com.seatlock.catalog.domain.Theatre;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface TheatreRepository extends JpaRepository<Theatre, UUID> {

    List<Theatre> findAllByOrderByCityAscNameAsc();

    List<Theatre> findByCityIgnoreCaseOrderByNameAsc(String city);

    /** Every theatre city, once ignoring case (the city filter matches ignoring case, served by the lower(city) index). */
    @Query(value = "SELECT min(city) FROM theatres GROUP BY lower(city) ORDER BY lower(city)", nativeQuery = true)
    List<String> findDistinctCities();
}
