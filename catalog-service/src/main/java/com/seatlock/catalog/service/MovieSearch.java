package com.seatlock.catalog.service;

import java.time.LocalDate;

/**
 * Optional movie-search filters; null means "not filtered". A record, so it has value equality and a stable
 * {@code toString()}: it also serves as the cache key for search results.
 *
 * @param query    substring of the title
 * @param city     the movie must be showing in this city
 * @param date     the movie must have a show on this local date (catalog time zone)
 */
public record MovieSearch(String query, String city, String genre, String language, LocalDate date) {

    /** Trims every text filter and turns blank ones into null, so "?city=" means no city filter. */
    public static MovieSearch of(String query, String city, String genre, String language, LocalDate date) {
        return new MovieSearch(clean(query), clean(city), clean(genre), clean(language), date);
    }

    private static String clean(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
