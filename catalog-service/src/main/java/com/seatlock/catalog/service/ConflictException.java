package com.seatlock.catalog.service;

import java.util.Map;

/**
 * The request is valid but clashes with the current state of the catalog. The API answers 409 with a problem
 * {@code type} of {@code urn:seatlock:problem:<reason slug>}, so a client can tell the cases apart.
 */
public class ConflictException extends RuntimeException {

    public enum Reason {
        /** Another show on the same screen overlaps in time. */
        SHOW_OVERLAP("show-overlap", "Show times overlap"),
        /** The screen already has shows, so its seats can no longer change. */
        LAYOUT_LOCKED("layout-locked", "Seat layout is locked"),
        /** Something still references the resource (e.g. a movie with shows). */
        RESOURCE_IN_USE("resource-in-use", "Resource is in use"),
        /** The theatre already has a screen with this name. */
        DUPLICATE_SCREEN("duplicate-screen", "Screen name already exists"),
        /**
         * The movie has shows, so its duration can no longer change: each show's stored end time (and with it the
         * screen's no-overlap rule) was computed from the old duration.
         */
        DURATION_LOCKED("duration-locked", "Movie duration is locked"),
        /**
         * A show's movie and screen cannot change: booking-service keys its seats, holds and bookings to the screen's
         * seat ids and copies the movie into every booking. Delete the show and schedule a new one instead.
         */
        SHOW_LOCKED("show-locked", "Show movie and screen are fixed"),
        /** The show has already started (or ended): it is history and can no longer be changed or deleted. */
        SHOW_STARTED("show-started", "Show has started");

        private final String slug;
        private final String title;

        Reason(String slug, String title) {
            this.slug = slug;
            this.title = title;
        }

        public String slug() {
            return slug;
        }

        public String title() {
            return title;
        }
    }

    private final Reason reason;
    private final Map<String, Object> properties;

    public ConflictException(Reason reason, String detail) {
        this(reason, detail, Map.of());
    }

    /** @param properties extra ProblemDetail members, e.g. {@code conflictingShow} for {@link Reason#SHOW_OVERLAP} */
    public ConflictException(Reason reason, String detail, Map<String, Object> properties) {
        super(detail);
        this.reason = reason;
        this.properties = Map.copyOf(properties);
    }

    public Reason reason() {
        return reason;
    }

    public Map<String, Object> properties() {
        return properties;
    }
}
