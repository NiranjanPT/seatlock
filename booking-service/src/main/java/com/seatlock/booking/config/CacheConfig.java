package com.seatlock.booking.config;

import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Configuration;

/**
 * Turns on Spring's cache abstraction. The caches themselves are declared in application.yml
 * ({@code spring.cache.*}): a local Caffeine cache, so no code is needed here.
 */
@Configuration(proxyBeanMethods = false)
@EnableCaching
public class CacheConfig {

    /** Each show's seats and prices from catalog-service ({@code CatalogClient}). */
    public static final String SHOW_SEATING = "show-seating";
}
