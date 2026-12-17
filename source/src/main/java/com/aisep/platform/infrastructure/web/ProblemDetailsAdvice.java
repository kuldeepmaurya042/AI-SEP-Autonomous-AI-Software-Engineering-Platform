package com.aisep.platform.infrastructure.web;

import com.aisep.shared.AisepException;
import com.aisep.shared.Correlation;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MultipartException;
import org.springframework.dao.DataIntegrityViolationException;
import org.apache.tomcat.util.http.InvalidParameterException;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Maps every error to RFC 9457 Problem Details with a stable {@code code} and the {@code
 * correlationId}. Internal details never reach the client (ERR-01, ERR-03, ERR-04, ERR-14).
 */
@RestControllerAdvice
class ProblemDetailsAdvice extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ProblemDetailsAdvice.class);

    @ExceptionHandler(AisepException.class)
    ResponseEntity<ProblemDetail> handleApplicationError(AisepException ex) {
        if (ex.status().is5xxServerError()) {
            log.error("Request failed with {}", ex.code(), ex);
        }
        ResponseEntity.BodyBuilder response = ResponseEntity.status(ex.status());
        ex.responseHeaders().forEach((name, value) -> response.header(name, value));
        return response.body(problem(ex.status(), ex.code(), ex.getMessage()));
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    ResponseEntity<ProblemDetail> handleVersionConflict(OptimisticLockingFailureException ex) {
        return build(
                HttpStatus.CONFLICT,
                "VERSION_CONFLICT",
                "The item was changed by someone else. Reload it and try again.");
    }

    /**
     * A body that is not valid multipart (a broken boundary, a truncated part) is the client's error,
     * not an internal one (Phase 7 ZAP finding, D-252). Too large uploads keep their own 413 handler.
     */
    @ExceptionHandler(MultipartException.class)
    ResponseEntity<ProblemDetail> handleBadMultipart(MultipartException ex) {
        log.debug("Malformed multipart request: {}", ex.getMessage());
        return build(HttpStatus.BAD_REQUEST, "INVALID_MULTIPART", "The upload could not be read. Send the file as multipart/form-data.");
    }

    /**
     * A query string the servlet container cannot parse (a parameter without a name, a broken
     * escape) is the client's error (Phase 7 ZAP retest, D-254).
     */
    @ExceptionHandler(InvalidParameterException.class)
    ResponseEntity<ProblemDetail> handleInvalidParameters(InvalidParameterException ex) {
        log.debug("Unparseable request parameters: {}", ex.getMessage());
        return build(HttpStatus.BAD_REQUEST, "INVALID_PARAMETERS", "The request parameters could not be read.");
    }

    /**
     * PostgreSQL refuses a value as data (SQLSTATE class 22: a NUL character, an invalid byte
     * sequence, a value of the wrong form). The value came from the request, so the request is
     * refused with 400 instead of an internal error (Phase 7 ZAP retest, D-254). Constraint
     * violations (class 23) stay internal errors: they mean a check is missing in the code.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<ProblemDetail> handleDataException(DataIntegrityViolationException ex) {
        String state = sqlState(ex);
        if (state != null && state.startsWith("22")) {
            log.warn("Request refused: PostgreSQL rejected a value as data (SQLSTATE {})", state);
            return build(HttpStatus.BAD_REQUEST, "INVALID_INPUT",
                    "The request contains characters or values that cannot be stored, such as a NUL character.");
        }
        return handleUnexpected(ex);
    }

    private static @Nullable String sqlState(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof java.sql.SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        return null;
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> handleUnexpected(Exception ex) {
        if (DatabaseUnavailable.is(ex)) {
            log.warn("Request failed: database unavailable ({})", ex.getClass().getSimpleName());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", DatabaseUnavailable.RETRY_AFTER_SECONDS)
                    .body(problem(HttpStatus.SERVICE_UNAVAILABLE, "DATABASE_UNAVAILABLE", DatabaseUnavailable.DETAIL));
        }
        log.error("Unhandled exception", ex);
        return build(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "INTERNAL_ERROR",
                "An unexpected error occurred. Quote the correlation ID when reporting it.");
    }

    @Override
    protected @Nullable ResponseEntity<Object> handleMaxUploadSizeExceededException(
            org.springframework.web.multipart.MaxUploadSizeExceededException ex,
            HttpHeaders headers,
            HttpStatusCode status,
            WebRequest request) {
        return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
                .body(problem(HttpStatus.CONTENT_TOO_LARGE, "FILE_TOO_LARGE", "The file is larger than the upload limit."));
    }

    @Override
    protected @Nullable ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex,
            HttpHeaders headers,
            HttpStatusCode status,
            WebRequest request) {
        ProblemDetail problem =
                problem(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "The request is not valid.");
        List<Map<String, String>> errors =
                ex.getBindingResult().getFieldErrors().stream()
                        .map(
                                error ->
                                        Map.of(
                                                "field",
                                                error.getField(),
                                                "message",
                                                String.valueOf(error.getDefaultMessage())))
                        .toList();
        problem.setProperty("errors", errors);
        return ResponseEntity.badRequest().body(problem);
    }

    /** Adds {@code code} and {@code correlationId} to problems produced by Spring MVC itself. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex,
            @Nullable Object body,
            HttpHeaders headers,
            HttpStatusCode statusCode,
            WebRequest request) {
        ResponseEntity<Object> response =
                super.handleExceptionInternal(ex, body, headers, statusCode, request);
        if (response != null && response.getBody() instanceof ProblemDetail problem) {
            if (problem.getProperties() == null || !problem.getProperties().containsKey("code")) {
                HttpStatus resolved = HttpStatus.resolve(statusCode.value());
                String code =
                        resolved != null
                                ? resolved.name()
                                : "HTTP_" + statusCode.value();
                problem.setProperty("code", code);
            }
            problem.setProperty("correlationId", Correlation.currentOrNew());
        }
        return response;
    }

    private static ResponseEntity<ProblemDetail> build(
            HttpStatus status, String code, @Nullable String detail) {
        return ResponseEntity.status(status).body(problem(status, code, detail));
    }

    private static ProblemDetail problem(HttpStatus status, String code, @Nullable String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(status.getReasonPhrase());
        problem.setType(URI.create("urn:aisep:problem:" + code.toLowerCase(Locale.ROOT)));
        problem.setProperty("code", code);
        problem.setProperty("correlationId", Correlation.currentOrNew());
        return problem;
    }
}
