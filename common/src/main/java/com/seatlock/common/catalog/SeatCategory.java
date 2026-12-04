package com.seatlock.common.catalog;

/**
 * Seat categories, cheapest first. Shared because catalog-service defines layouts and prices with them and
 * booking-service charges for held seats by them.
 */
public enum SeatCategory {
    SILVER,
    GOLD,
    RECLINER
}
