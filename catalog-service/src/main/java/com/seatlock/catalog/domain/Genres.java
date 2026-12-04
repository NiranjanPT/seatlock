package com.seatlock.catalog.domain;

import java.util.List;
import java.util.Locale;

/**
 * One spelling per genre, so the genre filter can use an exact (indexable) array match: every word is capitalised,
 * including after a hyphen. {@code "sci-fi"}, {@code "SCI-FI"} and {@code " Sci-fi "} all become {@code "Sci-Fi"}.
 * Applied both when a movie is saved and to the {@code genre} query parameter.
 */
public final class Genres {

    private Genres() {
    }

    public static String normalise(String genre) {
        String lower = genre.trim().toLowerCase(Locale.ROOT);
        StringBuilder result = new StringBuilder(lower.length());
        boolean startOfWord = true;
        for (char c : lower.toCharArray()) {
            result.append(startOfWord ? Character.toUpperCase(c) : c);
            startOfWord = c == ' ' || c == '-';
        }
        return result.toString();
    }

    /** Normalises every genre and drops duplicates, keeping the first occurrence's position. */
    public static List<String> normalise(List<String> genres) {
        return genres.stream().map(Genres::normalise).distinct().toList();
    }
}
