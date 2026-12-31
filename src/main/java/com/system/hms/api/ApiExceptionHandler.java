package com.system.hms.api;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;

@RestControllerAdvice
public class ApiExceptionHandler {
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, Object>> status(ResponseStatusException exception) {
        HttpStatus status = HttpStatus.valueOf(exception.getStatusCode().value());
        return ResponseEntity.status(status).body(Map.of(
                "code", status.name(), "message", exception.getReason() == null ? status.getReasonPhrase() : exception.getReason()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> validation(MethodArgumentNotValidException exception) {
        Map<String, String> fields = new LinkedHashMap<>();
        exception.getBindingResult().getFieldErrors().forEach(error ->
                fields.putIfAbsent(error.getField(), error.getDefaultMessage()));
        return ResponseEntity.badRequest().body(Map.of(
                "code", "VALIDATION_ERROR", "message", "Please correct the highlighted fields.", "fieldErrors", fields));
    }

    @ExceptionHandler(EmptyResultDataAccessException.class)
    public ResponseEntity<Map<String, Object>> missingResource() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Map.of("code", "NOT_FOUND", "message", "The requested record was not found."));
    }

    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(ApiExceptionHandler.class);

    /**
     * Anything else. Spring's own answers (a 404 for an unknown path, a 405 for
     * the wrong method) are left to Spring - turning those into a 500 would
     * hide the real problem - and everything else is logged and answered in the
     * shape the frontend expects.
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> unexpected(Exception exception) throws Exception {
        if (exception instanceof org.springframework.web.ErrorResponse) {
            throw exception;
        }
        LOG.error("unhandled error", exception);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of(
                "code", "ERROR", "message", "Something went wrong on our side. Please try again."));
    }

    /**
     * A row the database refused: a duplicate phone number, a bed that is
     * already taken, a check that did not hold.
     *
     * <p>The message names none of them on purpose. Guessing at the cause was
     * wrong more often than right - a negative amount came back as "duplicate
     * phone numbers" - so the constraint goes to the log and the owner gets a
     * sentence that is always true.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Map<String, Object>> conflict(DataIntegrityViolationException exception) {
        LOG.warn("a change was refused by the database", exception);
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("code", "CONFLICT", "message", "This change conflicts with an existing record. Check the details and try again."));
    }
}