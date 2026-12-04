package com.seatlock.booking.service;

import org.springframework.dao.DataIntegrityViolationException;

/** Helpers for recognising which database constraint rejected a write. */
final class Constraints {

    private Constraints() {
    }

    /** True if {@code e} (or one of its causes) reports a violation of the named constraint. */
    static boolean violated(DataIntegrityViolationException e, String constraintName) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t.getMessage() != null && t.getMessage().contains(constraintName)) {
                return true;
            }
        }
        return false;
    }
}
