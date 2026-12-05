package com.seatlock.catalog.service;

import com.seatlock.catalog.api.dto.MovieFiltersResponse;
import com.seatlock.catalog.config.CacheNames;
import com.seatlock.catalog.repository.MovieRepository;
import com.seatlock.catalog.repository.TheatreRepository;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Filter options for browsing (cities, genres, languages), read from the data itself. One small response that every
 * visitor of the movies page asks for, so it is cached under a single key; movie and theatre writes evict it.
 */
@Service
public class FilterOptionsService {

    /** The only key of {@link CacheNames#MOVIE_FILTERS}: there are no parameters. */
    static final String KEY = "all";

    private final MovieRepository movies;
    private final TheatreRepository theatres;

    public FilterOptionsService(MovieRepository movies, TheatreRepository theatres) {
        this.movies = movies;
        this.theatres = theatres;
    }

    @Cacheable(cacheNames = CacheNames.MOVIE_FILTERS, key = "'" + KEY + "'")
    @Transactional(readOnly = true)
    public MovieFiltersResponse filters() {
        return new MovieFiltersResponse(theatres.findDistinctCities(), movies.findDistinctGenres(),
                movies.findDistinctLanguages());
    }
}
