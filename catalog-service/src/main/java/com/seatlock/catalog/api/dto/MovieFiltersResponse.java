package com.seatlock.catalog.api.dto;

import java.util.List;

/**
 * The values the browse page can filter by, so the frontend never hard-codes a list that drifts from the data. Each
 * list is distinct ignoring case and sorted alphabetically ignoring case.
 *
 * @param cities    cities that have at least one theatre
 * @param genres    genres of any movie (stored normalised, e.g. "Sci-Fi")
 * @param languages languages of any movie
 */
public record MovieFiltersResponse(List<String> cities, List<String> genres, List<String> languages) {
}
