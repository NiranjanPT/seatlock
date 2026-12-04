package com.seatlock.catalog.service;

import com.seatlock.catalog.domain.Genres;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Locale;
import java.util.UUID;

/**
 * Redis keys for the parameterised caches, used from {@code @Cacheable(key = ...)}. Filters are normalised the same
 * way the queries treat them (case-insensitive city and language, canonical genre), so {@code ?city=Pune} and
 * {@code ?city=pune} share one entry. Values are URL-encoded, so keys contain no spaces and are easy to handle in
 * {@code redis-cli}, e.g. {@code catalog::movies:v1::q=&city=navi+mumbai&genre=Action&language=&date=&page=0&size=20}.
 */
public final class CacheKeys {

    private CacheKeys() {
    }

    public static String search(MovieSearch search, int page, int size) {
        return "q=" + encode(lower(search.query()))
                + "&city=" + encode(lower(search.city()))
                + "&genre=" + encode(search.genre() == null ? null : Genres.normalise(search.genre()))
                + "&language=" + encode(lower(search.language()))
                + "&date=" + (search.date() == null ? "" : search.date())
                + "&page=" + page + "&size=" + size;
    }

    public static String showtimes(UUID movieId, String city, LocalDate date) {
        return movieId + "&city=" + encode(lower(city)) + "&date=" + (date == null ? "" : date);
    }

    private static String lower(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }

    private static String encode(String value) {
        return value == null ? "" : URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
