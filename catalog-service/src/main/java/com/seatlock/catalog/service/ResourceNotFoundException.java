package com.seatlock.catalog.service;

/** The requested movie, theatre, screen, layout or show does not exist. The API answers 404. */
public class ResourceNotFoundException extends RuntimeException {

    public ResourceNotFoundException(String resource, Object id) {
        super(resource + " " + id + " not found");
    }
}
