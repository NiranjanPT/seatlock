package com.seatlock.catalog.api;

import com.seatlock.catalog.api.dto.MovieResponse;
import com.seatlock.catalog.api.dto.MovieSummaryResponse;
import com.seatlock.catalog.domain.Movie;
import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

/**
 * Movie entity → DTOs, generated at compile time (plain getter calls, no reflection). {@code unmappedTargetPolicy =
 * ERROR}: a DTO field that nothing fills breaks the build instead of silently staying null.
 */
@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface MovieMapper {

    MovieResponse toResponse(Movie movie);

    MovieSummaryResponse toSummary(Movie movie);
}
