package com.seatlock.catalog.api.dto;

/**
 * Counts for the admin home: the first-run checklist (CLAUDE.md decision 10: theatre → screen + layout → movie +
 * poster → show) is ticked from these, and they double as quick stats once the system is set up.
 *
 * @param screensWithLayout screens that have a seat layout (shows can only be scheduled on those)
 * @param moviesWithPoster  movies whose poster upload was confirmed
 * @param upcomingShows     shows that have not started yet
 */
public record AdminOverviewResponse(long theatres, long screens, long screensWithLayout, long movies,
        long moviesWithPoster, long shows, long upcomingShows) {
}
