package pt.isep.sidis.flightoperations.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

/**
 * Return REST errors without a second servlet error dispatch to /error.
 * The JWT policy intentionally denies unmapped endpoints, which otherwise
 * can mask a dependency's 503 as a 403 on the error dispatch.
 */
@RestControllerAdvice(assignableTypes = {
        ScheduledFlightController.class, ScheduledFlightVersionController.class
})
public class ScheduledFlightErrorHandler {

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ProblemDetail> handle(ResponseStatusException error) {
        String detail = error.getStatusCode().value() == HttpStatus.SERVICE_UNAVAILABLE.value()
                ? "A required dependency is unavailable. Retry later."
                : error.getReason();
        if (detail == null) {
            detail = "The scheduled flight request could not be processed.";
        }
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(error.getStatusCode(), detail);
        return ResponseEntity.status(error.getStatusCode()).body(problem);
    }
}
