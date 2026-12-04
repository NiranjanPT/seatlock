package com.seatlock.booking.api;

import com.seatlock.booking.api.dto.BookingResponse;
import com.seatlock.booking.api.dto.CheckoutRequest;
import com.seatlock.booking.api.dto.PageResponse;
import com.seatlock.booking.config.AuthenticatedUser;
import com.seatlock.booking.config.OpenApiConfig;
import com.seatlock.booking.service.BookingService;
import com.seatlock.booking.service.CheckoutResult;
import com.seatlock.booking.service.CheckoutService;
import com.seatlock.booking.service.IdempotencyKeyRequiredException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Bookings: checkout (the saga) and reading bookings. The gateway (P6) routes {@code /api/v1/bookings/**} here.
 */
@RestController
@RequestMapping("/api/v1/bookings")
@Tag(name = "Bookings")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
public class BookingController {

    public static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    /** Set on a response that was not computed now but returned from an earlier request with the same key. */
    public static final String IDEMPOTENT_REPLAYED = "Idempotent-Replayed";

    /** Printable ASCII without spaces, up to 100 characters (a UUID is typical). */
    private static final Pattern VALID_KEY = Pattern.compile("[!-~]{1,100}");

    private final CheckoutService checkout;
    private final BookingService bookings;
    private final BookingMapper mapper;

    public BookingController(CheckoutService checkout, BookingService bookings, BookingMapper mapper) {
        this.checkout = checkout;
        this.bookings = bookings;
        this.mapper = mapper;
    }

    @PostMapping
    @Operation(summary = "Check out a hold: pay and book its seats",
            description = """
                    Requires an Idempotency-Key header (e.g. a fresh UUID per checkout attempt). Retrying with the same \
                    key never charges or books twice: it returns the first response again, with header \
                    Idempotent-Replayed: true. 201 = CONFIRMED. Failures are problems with bookingId: 402 \
                    payment-declined, 502 payment-error, 409 hold-lost / checkout-abandoned; in all of them the seats \
                    are released.""",
            responses = {
                    @ApiResponse(responseCode = "201", description = "Booking confirmed",
                            content = @Content(schema = @Schema(implementation = BookingResponse.class))),
                    @ApiResponse(responseCode = "402", description = "Payment declined; seats released"),
                    @ApiResponse(responseCode = "409", description = "Hold not usable, checkout in progress, or hold"
                            + " lost during payment"),
                    @ApiResponse(responseCode = "422", description = "Idempotency-Key reused for another request")})
    ResponseEntity<String> checkout(
            @Parameter(description = "Unique per checkout attempt; reuse it only to retry the same request")
            @RequestHeader(name = IDEMPOTENCY_KEY, required = false) String idempotencyKey,
            @Valid @RequestBody CheckoutRequest request,
            @AuthenticationPrincipal AuthenticatedUser user) {
        CheckoutResult result = checkout.checkout(user, requireKey(idempotencyKey), request.holdId(),
                request.simulateOrDefault());
        ResponseEntity.BodyBuilder response = ResponseEntity.status(result.status())
                .contentType(result.isProblem() ? MediaType.APPLICATION_PROBLEM_JSON : MediaType.APPLICATION_JSON)
                .header(IDEMPOTENT_REPLAYED, Boolean.toString(result.replayed()));
        if (!result.isProblem()) {
            response.location(URI.create("/api/v1/bookings/" + result.bookingId()));
        }
        return response.body(result.body());
    }

    @GetMapping("/me")
    @Operation(summary = "Your bookings, newest first")
    PageResponse<BookingResponse> mine(
            @RequestParam(defaultValue = "0") @Min(0) @Max(10_000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return PageResponse.of(bookings.mine(user.id(), page, size), mapper::toResponse);
    }

    @GetMapping("/{bookingId}")
    @Operation(summary = "One booking (yours, or any for an ADMIN), with its ticket code once confirmed")
    BookingResponse get(@PathVariable UUID bookingId, @AuthenticationPrincipal AuthenticatedUser user) {
        return mapper.toResponse(bookings.get(user, bookingId));
    }

    @PostMapping("/{bookingId}/cancel")
    @Operation(summary = "Cancel your confirmed booking",
            description = "Until seatlock.booking.cancel-cutoff (default 2 h) before the show. The seats go back on"
                    + " sale and the amount is refunded. Idempotent: cancelling again returns the cancelled booking.")
    BookingResponse cancel(@PathVariable UUID bookingId, @AuthenticationPrincipal AuthenticatedUser user) {
        return mapper.toResponse(bookings.cancel(user, bookingId));
    }

    private static String requireKey(String key) {
        if (key == null || key.isBlank()) {
            throw new IdempotencyKeyRequiredException("The Idempotency-Key header is required for checkout");
        }
        if (!VALID_KEY.matcher(key).matches()) {
            throw new IdempotencyKeyRequiredException(
                    "The Idempotency-Key must be 1-100 printable ASCII characters without spaces");
        }
        return key;
    }
}
