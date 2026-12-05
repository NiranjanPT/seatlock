package com.seatlock.booking.api;

import com.seatlock.booking.client.CatalogUnavailableException;
import com.seatlock.booking.service.ActiveHoldExistsException;
import com.seatlock.booking.service.BookingNotCancellableException;
import com.seatlock.booking.service.CancellationClosedException;
import com.seatlock.booking.service.CheckoutInProgressException;
import com.seatlock.booking.service.HoldConvertedException;
import com.seatlock.booking.service.HoldExpiredException;
import com.seatlock.booking.service.HoldNotActiveException;
import com.seatlock.booking.service.IdempotencyKeyRequiredException;
import com.seatlock.booking.service.IdempotencyKeyReusedException;
import com.seatlock.booking.service.InvalidDateRangeException;
import com.seatlock.booking.service.InvalidSeatsException;
import com.seatlock.booking.service.NotBookingOwnerException;
import com.seatlock.booking.service.NotHoldOwnerException;
import com.seatlock.booking.service.ResourceNotFoundException;
import com.seatlock.booking.service.SeatsUnavailableException;
import com.seatlock.booking.service.ShowStartedException;
import com.seatlock.common.error.ProblemTypes;
import com.seatlock.common.web.CorrelationIds;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Turns every error into an RFC 7807 {@code application/problem+json} body (same shape as auth and catalog).
 * Extending {@link ResponseEntityExceptionHandler} covers Spring MVC's own errors (malformed JSON, a bad UUID in the
 * path, wrong method, 404); the handlers below add domain, persistence and security exceptions.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    static final URI CONCURRENT_UPDATE = ProblemTypes.of("concurrent-update");
    static final URI CATALOG_UNAVAILABLE = ProblemTypes.of("catalog-unavailable");
    static final URI SEATS_UNAVAILABLE = ProblemTypes.of("seats-unavailable");
    static final URI ACTIVE_HOLD_EXISTS = ProblemTypes.of("active-hold-exists");
    static final URI SHOW_STARTED = ProblemTypes.of("show-started");
    static final URI HOLD_CONVERTED = ProblemTypes.of("hold-converted");
    static final URI HOLD_NOT_ACTIVE = ProblemTypes.of("hold-not-active");
    static final URI HOLD_EXPIRED = ProblemTypes.of("hold-expired");
    static final URI CHECKOUT_IN_PROGRESS = ProblemTypes.of("checkout-in-progress");
    static final URI IDEMPOTENCY_KEY_REUSED = ProblemTypes.of("idempotency-key-reused");
    static final URI MISSING_IDEMPOTENCY_KEY = ProblemTypes.of("missing-idempotency-key");
    static final URI BOOKING_NOT_CANCELLABLE = ProblemTypes.of("booking-not-cancellable");
    static final URI CANCELLATION_CLOSED = ProblemTypes.of("cancellation-closed");

    /** Some seats are taken. {@code seatIds} lists exactly those, so the UI can mark them and keep the rest. */
    @ExceptionHandler(SeatsUnavailableException.class)
    ProblemDetail handleSeatsUnavailable(SeatsUnavailableException ex, HttpServletRequest request) {
        ProblemDetail problem = problem(HttpStatus.CONFLICT, SEATS_UNAVAILABLE, "Seats unavailable",
                ex.getMessage(), request);
        problem.setProperty("seatIds", ex.seatIds());
        return problem;
    }

    /** The user already holds seats for this show; {@code holdId} lets the UI resume that hold. */
    @ExceptionHandler(ActiveHoldExistsException.class)
    ProblemDetail handleActiveHold(ActiveHoldExistsException ex, HttpServletRequest request) {
        ProblemDetail problem = problem(HttpStatus.CONFLICT, ACTIVE_HOLD_EXISTS, "Active hold exists",
                ex.getMessage(), request);
        problem.setProperty("holdId", ex.holdId());
        return problem;
    }

    @ExceptionHandler(ShowStartedException.class)
    ProblemDetail handleShowStarted(ShowStartedException ex, HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, SHOW_STARTED, "Show has started", ex.getMessage(), request);
    }

    @ExceptionHandler(HoldConvertedException.class)
    ProblemDetail handleConverted(HoldConvertedException ex, HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, HOLD_CONVERTED, "Hold already checked out", ex.getMessage(), request);
    }

    @ExceptionHandler(HoldNotActiveException.class)
    ProblemDetail handleHoldNotActive(HoldNotActiveException ex, HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, HOLD_NOT_ACTIVE, "Hold not active", ex.getMessage(), request);
    }

    @ExceptionHandler(HoldExpiredException.class)
    ProblemDetail handleHoldExpired(HoldExpiredException ex, HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, HOLD_EXPIRED, "Hold expired", ex.getMessage(), request);
    }

    /** Another checkout of this hold (or with this key) is still running: retry later with the same key. */
    @ExceptionHandler(CheckoutInProgressException.class)
    ProblemDetail handleCheckoutInProgress(CheckoutInProgressException ex, HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, CHECKOUT_IN_PROGRESS, "Checkout in progress", ex.getMessage(), request);
    }

    /** The same Idempotency-Key with a different body: a client bug, so 422 rather than a replay. */
    @ExceptionHandler(IdempotencyKeyReusedException.class)
    ProblemDetail handleKeyReused(IdempotencyKeyReusedException ex, HttpServletRequest request) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, IDEMPOTENCY_KEY_REUSED, "Idempotency key reused",
                ex.getMessage(), request);
    }

    @ExceptionHandler(IdempotencyKeyRequiredException.class)
    ProblemDetail handleKeyRequired(IdempotencyKeyRequiredException ex, HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, MISSING_IDEMPOTENCY_KEY, "Idempotency key required", ex.getMessage(),
                request);
    }

    @ExceptionHandler(BookingNotCancellableException.class)
    ProblemDetail handleNotCancellable(BookingNotCancellableException ex, HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, BOOKING_NOT_CANCELLABLE, "Booking not cancellable", ex.getMessage(),
                request);
    }

    @ExceptionHandler(CancellationClosedException.class)
    ProblemDetail handleCancellationClosed(CancellationClosedException ex, HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, CANCELLATION_CLOSED, "Cancellation closed", ex.getMessage(), request);
    }

    /** Same 400 shape as Bean Validation. */
    @ExceptionHandler(InvalidDateRangeException.class)
    ProblemDetail handleInvalidRange(InvalidDateRangeException ex, HttpServletRequest request) {
        ProblemDetail problem = problem(HttpStatus.BAD_REQUEST, ProblemTypes.VALIDATION_FAILED, "Validation failed",
                "One or more fields are invalid.", request);
        problem.setProperty("errors", Map.of("from", ex.getMessage()));
        return problem;
    }

    @ExceptionHandler(NotBookingOwnerException.class)
    ProblemDetail handleNotBookingOwner(NotBookingOwnerException ex, HttpServletRequest request) {
        return problem(HttpStatus.FORBIDDEN, ProblemTypes.FORBIDDEN, "Forbidden",
                "This booking belongs to another user.", request);
    }

    /** Same 400 shape as Bean Validation, for the seat rules only the service can check. */
    @ExceptionHandler(InvalidSeatsException.class)
    ProblemDetail handleInvalidSeats(InvalidSeatsException ex, HttpServletRequest request) {
        ProblemDetail problem = problem(HttpStatus.BAD_REQUEST, ProblemTypes.VALIDATION_FAILED, "Validation failed",
                "One or more fields are invalid.", request);
        problem.setProperty("errors", Map.of("seatIds", ex.getMessage()));
        return problem;
    }

    @ExceptionHandler(NotHoldOwnerException.class)
    ProblemDetail handleNotOwner(NotHoldOwnerException ex, HttpServletRequest request) {
        return problem(HttpStatus.FORBIDDEN, ProblemTypes.FORBIDDEN, "Forbidden", "This hold belongs to another user.",
                request);
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    ProblemDetail handleNotFound(ResourceNotFoundException ex, HttpServletRequest request) {
        return problem(HttpStatus.NOT_FOUND, ProblemTypes.NOT_FOUND, "Not found", ex.getMessage(), request);
    }

    /** catalog-service failed or timed out: a dependency problem, not a bug in the request. Already logged. */
    @ExceptionHandler(CatalogUnavailableException.class)
    ProblemDetail handleCatalogUnavailable(CatalogUnavailableException ex, HttpServletRequest request) {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, CATALOG_UNAVAILABLE, "Catalog unavailable",
                "Show details are temporarily unavailable. Please try again shortly.", request);
    }

    /** Someone else changed the row since it was read (JPA {@code @Version}): reload and retry. */
    @ExceptionHandler(OptimisticLockingFailureException.class)
    ProblemDetail handleStaleUpdate(OptimisticLockingFailureException ex, HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, CONCURRENT_UPDATE, "Concurrent update",
                "The resource was changed by another request. Reload it and try again.", request);
    }

    /**
     * PostgreSQL gave up waiting for a row lock or broke a deadlock. Only possible when Redis is down and racing holds
     * reach the database directly; the client can simply retry.
     */
    @ExceptionHandler(PessimisticLockingFailureException.class)
    ProblemDetail handleLockFailure(PessimisticLockingFailureException ex, HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, CONCURRENT_UPDATE, "Concurrent update",
                "Another request was changing the same seats. Please try again.", request);
    }

    /** A database constraint the service did not anticipate. The constraint name stays in the log. */
    @ExceptionHandler(DataIntegrityViolationException.class)
    ProblemDetail handleIntegrity(DataIntegrityViolationException ex, HttpServletRequest request) {
        log.info("Constraint violation on {} {}: {}", request.getMethod(), request.getRequestURI(),
                ex.getMostSpecificCause().getMessage());
        return problem(HttpStatus.CONFLICT, ProblemTypes.CONFLICT, "Conflict",
                "The request conflicts with the current state.", request);
    }

    /** Raised by the security chain's entry point: no valid access token on a protected endpoint. */
    @ExceptionHandler(AuthenticationException.class)
    ResponseEntity<ProblemDetail> handleUnauthenticated(AuthenticationException ex, HttpServletRequest request) {
        ProblemDetail body = problem(HttpStatus.UNAUTHORIZED, ProblemTypes.UNAUTHORIZED, "Unauthorized",
                "A valid access token is required.", request);
        // RFC 6750: tell the client which authentication scheme to use
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).header(HttpHeaders.WWW_AUTHENTICATE, "Bearer").body(body);
    }

    @ExceptionHandler(AccessDeniedException.class)
    ProblemDetail handleForbidden(AccessDeniedException ex, HttpServletRequest request) {
        return problem(HttpStatus.FORBIDDEN, ProblemTypes.FORBIDDEN, "Forbidden",
                "You do not have permission to perform this action.", request);
    }

    /** Last resort: log the details, return nothing internal. */
    @ExceptionHandler(Exception.class)
    ProblemDetail handleUnexpected(Exception ex, HttpServletRequest request) {
        log.error("Unexpected error on {} {}", request.getMethod(), request.getRequestURI(), ex);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, ProblemTypes.INTERNAL_ERROR, "Internal server error",
                "An unexpected error occurred.", request);
    }

    /** Bean Validation on a request body: 400 with an {@code errors} map of field name to message. */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        ex.getBindingResult().getFieldErrors()
                .forEach(error -> errors.putIfAbsent(error.getField(), error.getDefaultMessage()));
        return validationProblem(ex.getBody(), errors, ex, headers, status, request);
    }

    /** Bean Validation on parameters: same 400 shape, keyed by parameter name. */
    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(
            HandlerMethodValidationException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        ex.getParameterValidationResults().forEach(result -> result.getResolvableErrors().forEach(error ->
                errors.putIfAbsent(result.getMethodParameter().getParameterName(), error.getDefaultMessage())));
        return validationProblem(ex.getBody(), errors, ex, headers, status, request);
    }

    private ResponseEntity<Object> validationProblem(ProblemDetail body, Map<String, String> errors, Exception ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        body.setType(ProblemTypes.VALIDATION_FAILED);
        body.setTitle("Validation failed");
        body.setDetail("One or more fields are invalid.");
        body.setProperty("errors", errors);
        return handleExceptionInternal(ex, body, headers, status, request);
    }

    static ProblemDetail problem(HttpStatus status, URI type, String title, String detail, HttpServletRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(type);
        problem.setTitle(title);
        problem.setInstance(URI.create(request.getRequestURI()));
        addCorrelationId(problem);
        return problem;
    }

    /**
     * Every response body this advice writes passes here, including Spring MVC's own errors (404 for an unknown path,
     * 405, an unreadable body), which {@link ResponseEntityExceptionHandler} renders with {@code type: about:blank}.
     * Those get the type the gateway uses for the same status ({@link ProblemTypes#slugForStatus}); MVC's title is
     * already the reason phrase and its detail is written for clients. Every problem also gets the request's
     * {@code correlationId}, so one format comes back whether the gateway or a service answered.
     */
    @Override
    protected ResponseEntity<Object> createResponseEntity(
            @Nullable Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        if (body instanceof ProblemDetail problem) {
            URI type = problem.getType();
            if (type == null || "about:blank".equals(type.toString())) {
                HttpStatus known = HttpStatus.resolve(statusCode.value());
                problem.setType(ProblemTypes.of(ProblemTypes.slugForStatus(statusCode.value(),
                        known != null ? known.getReasonPhrase() : null)));
            }
            addCorrelationId(problem);
        }
        return super.createResponseEntity(body, headers, statusCode, request);
    }

    /** The id the CorrelationIdFilter put into the MDC for this request (it runs before every other filter). */
    private static void addCorrelationId(ProblemDetail problem) {
        String correlationId = MDC.get(CorrelationIds.MDC_KEY);
        if (correlationId != null) {
            problem.setProperty(CorrelationIds.PROBLEM_PROPERTY, correlationId);
        }
    }
}
