package com.seatlock.booking.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * {@code seatlock.catalog.*}: how booking-service reaches catalog-service's internal API (CLAUDE.md decision 4).
 *
 * @param baseUrl        catalog-service itself, not the gateway ({@code CATALOG_URL})
 * @param connectTimeout give up if catalog cannot even be reached within this time
 * @param readTimeout    give up if catalog accepted the call but does not answer within this time
 */
@Validated
@ConfigurationProperties("seatlock.catalog")
public record CatalogProperties(
        @NotBlank String baseUrl,
        @NotNull Duration connectTimeout,
        @NotNull Duration readTimeout) {
}
