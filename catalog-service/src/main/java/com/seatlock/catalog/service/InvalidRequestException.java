package com.seatlock.catalog.service;

/**
 * The request passed field validation but breaks a business rule that needs data to check, e.g. a show that does not
 * price every seat category of its screen. The API answers 400 with {@code type urn:seatlock:problem:<slug>}.
 */
public class InvalidRequestException extends RuntimeException {

    private final String slug;
    private final String title;

    public InvalidRequestException(String slug, String title, String detail) {
        super(detail);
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
