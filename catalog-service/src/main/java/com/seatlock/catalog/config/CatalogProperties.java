package com.seatlock.catalog.config;

import jakarta.validation.constraints.NotNull;
import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * {@code seatlock.catalog.*}.
 *
 * @param timeZone the cinemas' time zone; turns a date filter ("shows on 10 Dec") into a UTC instant range
 */
@Validated
@ConfigurationProperties("seatlock.catalog")
public record CatalogProperties(@NotNull ZoneId timeZone) {
}
