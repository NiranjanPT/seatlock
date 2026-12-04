package com.seatlock.booking.service;

import com.seatlock.booking.api.BookingMapper;
import com.seatlock.booking.domain.Booking;
import com.seatlock.booking.domain.FailureReason;
import com.seatlock.common.error.ProblemTypes;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The response a finished checkout gets, built from the booking's final state. It is stored in
 * {@code idempotency_keys} in the same transaction that finishes the booking (confirm, compensate, recovery), which is
 * why it is built here, below the controller:
 * <ul>
 *   <li>CONFIRMED → 201 with the booking</li>
 *   <li>FAILED → RFC 7807 problem with {@code bookingId} and {@code failureReason}: 402 {@code payment-declined},
 *       502 {@code payment-error}, 409 {@code hold-lost}, 409 {@code checkout-abandoned}</li>
 * </ul>
 */
@Component
public class CheckoutResponses {

    public static final URI PAYMENT_DECLINED = ProblemTypes.of("payment-declined");
    public static final URI PAYMENT_ERROR = ProblemTypes.of("payment-error");
    public static final URI HOLD_LOST = ProblemTypes.of("hold-lost");
    public static final URI CHECKOUT_ABANDONED = ProblemTypes.of("checkout-abandoned");

    static final String INSTANCE = "/api/v1/bookings";

    private final BookingMapper mapper;
    private final JsonMapper jsonMapper;

    public CheckoutResponses(BookingMapper mapper, JsonMapper jsonMapper) {
        this.mapper = mapper;
        this.jsonMapper = jsonMapper;
    }

    public CheckoutResult forBooking(Booking booking) {
        return switch (booking.getStatus()) {
            case CONFIRMED, CANCELLED -> new CheckoutResult(HttpStatus.CREATED.value(),
                    jsonMapper.writeValueAsString(mapper.toResponse(booking)), booking.getId(), false);
            case FAILED -> failed(booking);
            case PENDING_PAYMENT -> throw new IllegalStateException("Booking " + booking.getId() + " is not finished");
        };
    }

    private CheckoutResult failed(Booking booking) {
        FailureReason reason = booking.getFailureReason();
        return switch (reason) {
            case PAYMENT_DECLINED -> problem(booking, HttpStatus.PAYMENT_REQUIRED, PAYMENT_DECLINED,
                    "Payment declined", "The payment was declined. Your seats have been released.");
            case PAYMENT_ERROR -> problem(booking, HttpStatus.BAD_GATEWAY, PAYMENT_ERROR, "Payment failed",
                    "The payment provider did not respond. Any amount taken will be refunded and your seats have been"
                            + " released.");
            case HOLD_LOST -> problem(booking, HttpStatus.CONFLICT, HOLD_LOST, "Hold lost",
                    "Your hold ended before payment completed. The payment will be refunded; please hold the seats"
                            + " again.");
            case ABANDONED -> problem(booking, HttpStatus.CONFLICT, CHECKOUT_ABANDONED, "Checkout abandoned",
                    "Checkout did not complete in time. Any amount taken will be refunded and your seats have been"
                            + " released.");
        };
    }

    /** Same JSON shape as the ProblemDetail bodies of GlobalExceptionHandler. */
    private CheckoutResult problem(Booking booking, HttpStatus status, URI type, String title, String detail) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", type.toString());
        body.put("title", title);
        body.put("status", status.value());
        body.put("detail", detail);
        body.put("instance", INSTANCE);
        body.put("bookingId", booking.getId());
        body.put("failureReason", booking.getFailureReason());
        return new CheckoutResult(status.value(), jsonMapper.writeValueAsString(body), booking.getId(), false);
    }
}
