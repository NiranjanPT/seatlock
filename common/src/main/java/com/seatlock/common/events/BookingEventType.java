package com.seatlock.common.events;

/** What happened to a booking. Each type has its own Kafka topic ({@link BookingTopics#forType}). */
public enum BookingEventType {
    /** Payment taken, seats BOOKED, ticket issued. */
    CONFIRMED,
    /** The user cancelled a confirmed booking; seats are AVAILABLE again and a refund is owed. */
    CANCELLED,
    /** Checkout did not complete (payment declined or failed, hold lost, abandoned); seats were released. */
    FAILED
}
