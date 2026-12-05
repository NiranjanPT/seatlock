package com.seatlock.catalog.config;

/**
 * Names of the Redis caches; each one has its own value type, TTL and JSON serializer in {@link CacheConfig}.
 *
 * <p><b>Every name carries a schema version</b> ({@code :v<N>}, CLAUDE.md decision 9). The name is part of each Redis
 * key ({@code catalog::show-seating:v2::<id>}), so when a cached type's JSON shape changes, bumping N in the same commit
 * makes the new version read and write only new keys. Entries written by the previous version (still running during a
 * rolling update, or left in Redis) are never deserialised into the new type, and simply expire with their TTL. No
 * "flush Redis on deploy" step to forget.
 *
 * <p>Bump the version when a field of the cached type (or a type inside it) is added, removed, renamed or changes type.
 *
 * <p><b>Which admin write evicts what</b> (keep in step with the {@code @CacheEvict}s; a missing one serves stale
 * data for a whole TTL, and booking copies {@link #SHOW_SEATING}'s names into bookings for good):
 * <pre>
 * write                    | MOVIES | MOVIE | MOVIE_SHOWS | SHOW | SHOW_SEATING | MOVIE_FILTERS
 * -------------------------+--------+-------+-------------+------+--------------+--------------
 * movie create             |   all  |       |             |      |              |     all
 * movie update             |   all  |  id   |  (1)        |  all |  all         |     all
 * movie delete             |   all  |  id   |             |      |              |     all
 * poster confirm           |   all  |  id   |             |  all |              |
 * theatre create / delete  |        |       |             |      |              |     all
 * theatre update           |   all  |       |    all      |  all |  all         |     all
 * screen rename            |        |       |    all      |  all |  all         |
 * show create              |   all  |       |    all      |      |              |
 * show update / delete     |   all  |       |    all      |  id  |  id          |
 * </pre>
 * (1) Showtimes hold no movie fields; the only one that could change them, the duration, is locked once shows exist.
 * Screen create and layout changes evict nothing: no cached response contains them until a show exists. A theatre's
 * create and delete only change the city list ({@link #MOVIE_FILTERS}).
 */
public final class CacheNames {

    /** Movie search result pages: {@code PageResponse<MovieSummaryResponse>}. */
    public static final String MOVIES = "movies:v1";
    /** Movie details by id: {@code MovieResponse}. */
    public static final String MOVIE = "movie:v1";
    /** A movie's showtimes on a day: {@code MovieShowtimesResponse}. */
    public static final String MOVIE_SHOWS = "movie-shows:v1";
    /** Show details by id: {@code ShowDetailsResponse}. */
    public static final String SHOW = "show:v1";
    /**
     * booking-service's view of a show by id: {@code ShowSeatingInfo}. v2: P5 added the movie, theatre and screen names
     * (entries cached before that had none, and booking failed on them after the P5 deploy).
     */
    public static final String SHOW_SEATING = "show-seating:v2";
    /** The browse page's filter options (cities, genres, languages): {@code MovieFiltersResponse}, one key. */
    public static final String MOVIE_FILTERS = "movie-filters:v1";

    private CacheNames() {
    }
}
