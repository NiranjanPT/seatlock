package com.seatlock.catalog.repository;

import com.seatlock.catalog.domain.Theatre;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TheatreRepository extends JpaRepository<Theatre, UUID> {

    List<Theatre> findAllByOrderByCityAscNameAsc();

    List<Theatre> findByCityIgnoreCaseOrderByNameAsc(String city);
}
