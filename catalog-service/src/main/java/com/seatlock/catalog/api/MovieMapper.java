package com.seatlock.catalog.api;

import com.seatlock.catalog.api.dto.MovieResponse;
import com.seatlock.catalog.api.dto.MovieSummaryResponse;
import com.seatlock.catalog.domain.Movie;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

/**
 * Movie entity → DTOs, generated at compile time (plain getter calls, no reflection). {@code unmappedTargetPolicy =
 * ERROR}: a DTO field that nothing fills breaks the build instead of silently staying null.
 */
@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, injectionStrategy = InjectionStrategy.CONSTRUCTOR,
        unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface MovieMapper {

    @Mapping(target = "posterUrl", expression = "java(posterUrl(movie))")
    MovieResponse toResponse(Movie movie);

    @Mapping(target = "posterUrl", expression = "java(posterUrl(movie))")
    MovieSummaryResponse toSummary(Movie movie);

    /**
     * A stable API path, not the storage URL: it redirects to a fresh presigned URL on each request, so this value can
     * be cached for as long as we like without ever expiring.
     *
     * <p>{@code ?v=} names the poster object (each upload gets a new random key). Browsers cache the redirect for a few
     * minutes ({@code Cache-Control: private, max-age=300}); a new poster means a new URL, so pages show it at once
     * instead of the old one for up to five minutes. The redirect endpoint ignores the parameter.
     *
     * <p>(Inline on purpose: a separate {@code String -> String} method here would be picked up by MapStruct as a
     * converter for every String field.)
     */
    default String posterUrl(Movie movie) {
        String key = movie.getPosterKey();
        if (key == null) {
            return null;
        }
        // movies/<movieId>/<uuid>.jpg -> <uuid>
        String name = key.substring(key.lastIndexOf('/') + 1);
        int dot = name.lastIndexOf('.');
        return "/api/v1/movies/" + movie.getId() + "/poster?v=" + (dot > 0 ? name.substring(0, dot) : name);
    }
}
