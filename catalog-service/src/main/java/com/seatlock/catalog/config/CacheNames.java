package com.seatlock.catalog.config;

/** Names of the Redis caches; each one has its own value type, TTL and JSON serializer in {@link CacheConfig}. */
public final class CacheNames {

    /** Movie search result pages: {@code PageResponse<MovieSummaryResponse>}. */
    public static final String MOVIES = "movies";
    /** Movie details by id: {@code MovieResponse}. */
    public static final String MOVIE = "movie";
    /** A movie's showtimes on a day: {@code MovieShowtimesResponse}. */
    public static final String MOVIE_SHOWS = "movie-shows";
    /** Show details by id: {@code ShowDetailsResponse}. */
    public static final String SHOW = "show";
    /** booking-service's view of a show by id: {@code ShowSeatingInfo}. */
    public static final String SHOW_SEATING = "show-seating";

    private CacheNames() {
    }
}
