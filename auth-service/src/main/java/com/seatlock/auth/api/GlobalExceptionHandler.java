package com.seatlock.auth.api;

import com.seatlock.auth.service.EmailAlreadyRegisteredException;
import com.seatlock.auth.service.InvalidCredentialsException;
import com.seatlock.auth.service.InvalidRefreshTokenException;
import com.seatlock.auth.service.UserNotFoundException;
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
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Turns every error into an RFC 7807 {@code application/problem+json} body. Extending
 * {@link ResponseEntityExceptionHandler} covers Spring MVC's own errors (malformed JSON, wrong method, 404); the
 * handlers below add our domain and security exceptions.
 *
 * <p>Clients should branch on {@code type}. {@code detail} is for humans and never contains stack traces or
 * internals.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    static final URI EMAIL_ALREADY_REGISTERED = ProblemTypes.of("email-already-registered");
    static final URI INVALID_CREDENTIALS = ProblemTypes.of("invalid-credentials");
    static final URI INVALID_REFRESH_TOKEN = ProblemTypes.of("invalid-refresh-token");

    @ExceptionHandler(EmailAlreadyRegisteredException.class)
    ProblemDetail handleEmailTaken(EmailAlreadyRegisteredException ex, HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, EMAIL_ALREADY_REGISTERED, "Email already registered",
                ex.getMessage(), request);
    }

    @ExceptionHandler(InvalidCredentialsException.class)
    ProblemDetail handleBadCredentials(InvalidCredentialsException ex, HttpServletRequest request) {
        return problem(HttpStatus.UNAUTHORIZED, INVALID_CREDENTIALS, "Invalid credentials",
                ex.getMessage(), request);
    }

    @ExceptionHandler(InvalidRefreshTokenException.class)
    ProblemDetail handleBadRefreshToken(InvalidRefreshTokenException ex, HttpServletRequest request) {
        // The precise reason (unknown / expired / reused) is in the exception for logs only
        log.info("Refresh rejected: {}", ex.getMessage());
        return problem(HttpStatus.UNAUTHORIZED, INVALID_REFRESH_TOKEN, "Invalid refresh token",
                "The refresh token is invalid, expired or has already been used. Please log in again.", request);
    }

    @ExceptionHandler(UserNotFoundException.class)
    ProblemDetail handleUserNotFound(UserNotFoundException ex, HttpServletRequest request) {
        return problem(HttpStatus.NOT_FOUND, ProblemTypes.NOT_FOUND, "Not found", ex.getMessage(), request);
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

    /** Bean Validation failures: 400 with an {@code errors} map of field name to message. */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        ex.getBindingResult().getFieldErrors()
                .forEach(error -> errors.putIfAbsent(error.getField(), error.getDefaultMessage()));

        ProblemDetail body = ex.getBody();
        body.setType(ProblemTypes.VALIDATION_FAILED);
        body.setTitle("Validation failed");
        body.setDetail("One or more fields are invalid.");
        body.setProperty("errors", errors);
        return handleExceptionInternal(ex, body, headers, status, request);
    }

    private static ProblemDetail problem(
            HttpStatus status, URI type, String title, String detail, HttpServletRequest request) {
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
