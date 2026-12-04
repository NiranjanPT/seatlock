package com.seatlock.catalog.api;

import com.seatlock.catalog.api.dto.MovieResponse;
import com.seatlock.catalog.api.dto.MovieSummaryResponse;
import com.seatlock.catalog.domain.Movie;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

/**
 * Movie entity → DTOs, generated at compile time (plain getter calls, no reflection). {@code unmappedTargetPolicy =
 * ERROR}: a DTO field that nothing fills breaks the build instead of silently staying null.
 */
@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface MovieMapper {

    @Mapping(target = "posterUrl", expression = "java(posterUrl(movie))")
    MovieResponse toResponse(Movie movie);

    @Mapping(target = "posterUrl", expression = "java(posterUrl(movie))")
    MovieSummaryResponse toSummary(Movie movie);

    /**
     * A stable API path, not the storage URL: it redirects to a fresh presigned URL on each request, so this value can
     * be cached for as long as we like without ever expiring.
     */
    default String posterUrl(Movie movie) {
        return movie.getPosterKey() == null ? null : "/api/v1/movies/" + movie.getId() + "/poster";
    }
}
