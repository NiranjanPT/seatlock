package com.seatlock.catalog.config;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** {@code seatlock.cache.ttl.*}: time-to-live of each Redis cache (see {@link CacheNames}). */
@Validated
@ConfigurationProperties("seatlock.cache")
public record CacheProperties(@NotNull Ttl ttl) {

    public record Ttl(
            @NotNull Duration movies,
            @NotNull Duration movie,
            @NotNull Duration movieShows,
            @NotNull Duration show,
            @NotNull Duration showSeating,
            @NotNull Duration movieFilters) {
    }
}
