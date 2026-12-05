package com.seatlock.catalog.api;

import com.seatlock.catalog.service.ConflictException;
import com.seatlock.catalog.service.InvalidRequestException;
import com.seatlock.catalog.service.ResourceNotFoundException;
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
import software.amazon.awssdk.core.exception.SdkException;

/**
 * Turns every error into an RFC 7807 {@code application/problem+json} body (same shape as auth-service). Extending
 * {@link ResponseEntityExceptionHandler} covers Spring MVC's own errors (malformed JSON, a bad UUID in the path, wrong
 * method, 404); the handlers below add domain, persistence and security exceptions.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    static final URI CONCURRENT_UPDATE = ProblemTypes.of("concurrent-update");
    static final URI STORAGE_UNAVAILABLE = ProblemTypes.of("storage-unavailable");

    @ExceptionHandler(ResourceNotFoundException.class)
    ProblemDetail handleNotFound(ResourceNotFoundException ex, HttpServletRequest request) {
        return problem(HttpStatus.NOT_FOUND, ProblemTypes.NOT_FOUND, "Not found", ex.getMessage(), request);
    }

    @ExceptionHandler(ConflictException.class)
    ProblemDetail handleConflict(ConflictException ex, HttpServletRequest request) {
        ProblemDetail problem = problem(HttpStatus.CONFLICT, ProblemTypes.of(ex.reason().slug()), ex.reason().title(),
                ex.getMessage(), request);
        ex.properties().forEach(problem::setProperty);
        return problem;
    }

    @ExceptionHandler(InvalidRequestException.class)
    ProblemDetail handleInvalid(InvalidRequestException ex, HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, ProblemTypes.of(ex.slug()), ex.title(), ex.getMessage(), request);
    }

    /** Someone else changed the row since it was read (JPA {@code @Version}): reload and retry. */
    @ExceptionHandler(OptimisticLockingFailureException.class)
    ProblemDetail handleStaleUpdate(OptimisticLockingFailureException ex, HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, CONCURRENT_UPDATE, "Concurrent update",
                "The resource was changed by another request. Reload it and try again.", request);
    }

    /**
     * Waited longer than {@code lock_timeout} for a row lock (another admin is scheduling on, or re-laying-out, the same
     * screen) or lost a deadlock. Nothing was changed; the client can simply retry.
     */
    @ExceptionHandler(PessimisticLockingFailureException.class)
    ProblemDetail handleLockFailure(PessimisticLockingFailureException ex, HttpServletRequest request) {
        log.info("Lock not acquired on {} {}: {}", request.getMethod(), request.getRequestURI(),
                ex.getMostSpecificCause().getMessage());
        return problem(HttpStatus.CONFLICT, CONCURRENT_UPDATE, "Concurrent update",
                "Another request was changing the same screen. Please try again.", request);
    }

    /**
     * A database constraint the service checks did not anticipate, typically two requests racing past the same check
     * (e.g. creating two screens with the same name). The constraint name stays in the log, not in the response.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    ProblemDetail handleIntegrity(DataIntegrityViolationException ex, HttpServletRequest request) {
        log.info("Constraint violation on {} {}: {}", request.getMethod(), request.getRequestURI(),
                ex.getMostSpecificCause().getMessage());
        return problem(HttpStatus.CONFLICT, ProblemTypes.CONFLICT, "Conflict",
                "The request conflicts with the current state of the catalog.", request);
    }

    /** S3/MinIO could not be reached or refused the call: a dependency problem, not a bug in the request. */
    @ExceptionHandler(SdkException.class)
    ProblemDetail handleStorage(SdkException ex, HttpServletRequest request) {
        log.warn("Object storage call failed on {} {}: {}", request.getMethod(), request.getRequestURI(),
                ex.getMessage());
        return problem(HttpStatus.SERVICE_UNAVAILABLE, STORAGE_UNAVAILABLE, "Storage unavailable",
                "Poster storage is temporarily unavailable. Please try again later.", request);
    }

    /** Raised by the security chain's entry point: no valid access token on a protected endpoint. */
    @ExceptionHandler(AuthenticationException.class)
    ResponseEntity<ProblemDetail> handleUnauthenticated(AuthenticationException ex, HttpServletRequest request) {
        ProblemDetail body = problem(HttpStatus.UNAUTHORIZED, ProblemTypes.UNAUTHORIZED, "Unauthorized",
                "A valid access token is required.", request);
        // RFC 6750: tell the client which authentication scheme to use
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).header(HttpHeaders.WWW_AUTHENTICATE, "Bearer").body(body);
    }

    /** A signed-in user without the required role, from the URL rules or from {@code @PreAuthorize}. */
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

    /** Bean Validation on query parameters (e.g. {@code size=500}): same 400 shape, keyed by parameter name. */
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
