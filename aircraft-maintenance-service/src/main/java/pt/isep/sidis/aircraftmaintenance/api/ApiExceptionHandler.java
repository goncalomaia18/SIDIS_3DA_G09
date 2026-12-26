package pt.isep.sidis.aircraftmaintenance.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import pt.isep.sidis.aircraftmaintenance.eventsourcing.ConcurrencyConflictException;
import pt.isep.sidis.aircraftmaintenance.eventsourcing.DomainRuleViolationException;

import java.time.Instant;
import java.util.Map;

@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(ConcurrencyConflictException.class)
    public ResponseEntity<java.util.Map<String, Object>> handleOcc(ConcurrencyConflictException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                "error", "CONCURRENCY_CONFLICT",
                "message", ex.getMessage() != null ? ex.getMessage() : "",
                "aggregateId", ex.getAggregateId() != null ? ex.getAggregateId() : "",
                "expectedVersion", ex.getExpectedVersion(),
                "timestamp", Instant.now().toString()
        ));
    }

    @ExceptionHandler(DomainRuleViolationException.class)
    public ResponseEntity<java.util.Map<String, Object>> handleDomainViolation(DomainRuleViolationException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                "error", ex.getCode() != null ? ex.getCode() : "DOMAIN_RULE_VIOLATION",
                "message", ex.getMessage() != null ? ex.getMessage() : "",
                "timestamp", Instant.now().toString()
        ));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<java.util.Map<String, Object>> handleBadRequest(IllegalArgumentException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of(
                "error", "BAD_REQUEST",
                "message", ex.getMessage() != null ? ex.getMessage() : "",
                "timestamp", Instant.now().toString()
        ));
    }
}