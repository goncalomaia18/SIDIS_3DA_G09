package pt.isep.sidis.aircraftmaintenance.api;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import pt.isep.sidis.aircraftmaintenance.eventsourcing.*;
import pt.isep.sidis.aircraftmaintenance.saga.AircraftSagaService;
import pt.isep.sidis.aircraftmaintenance.saga.SagaContracts;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v3")
public class AircraftV3Controller {

    private final AircraftEventStoreService eventStoreService;
    private final ReadModelRebuilder readModelRebuilder;
    private final CurrentPrincipalProvider principalProvider;
    private final AircraftSagaService sagaService;
    private final ObjectProvider<Tracer> tracerProvider;

    public AircraftV3Controller(
            AircraftEventStoreService eventStoreService,
            ReadModelRebuilder readModelRebuilder,
            CurrentPrincipalProvider principalProvider,
            AircraftSagaService sagaService,
            ObjectProvider<Tracer> tracerProvider) {
        this.eventStoreService = eventStoreService;
        this.readModelRebuilder = readModelRebuilder;
        this.principalProvider = principalProvider;
        this.sagaService = sagaService;
        this.tracerProvider = tracerProvider;
    }

    public record ReserveRequest(
            String sagaId,
            String reservationId,
            String flightId,
            Instant startTime,
            Instant endTime
    ) {}

    public record ReasonRequest(String reason) {}
    public record ReturnRequest(String notes) {}

    // GET /api/v3/aircraft/{id}/state?at=2026-12-24T10:30:00Z
    @GetMapping("/aircraft/{id}/state")
    public ResponseEntity<AircraftAggregateState.StateView> getState(
            @PathVariable String id,
            @RequestParam(required = false) String at) {

        if (at == null || at.isBlank()) {
            AircraftAggregateState state = eventStoreService.loadCurrent(id);
            if (!state.isExists()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Aircraft not found: " + id);
            }
            return ResponseEntity.ok(state.toStateView(Instant.now()));
        }

        Instant target = parseInstant(at);
        AircraftAggregateState state = eventStoreService.loadAt(id, target)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "No state found for aircraft " + id + " at " + target
                ));
        return ResponseEntity.ok(state.toStateView(target));
    }

    @GetMapping("/aircraft/{id}/events")
    public ResponseEntity<List<StoredEvent>> getEvents(@PathVariable String id) {
        return ResponseEntity.ok(eventStoreService.listEvents(id));
    }

    @PostMapping("/aircraft/{id}/reservations")
    public ResponseEntity<SagaContracts.SagaReplyMessage> reserve(
            @PathVariable String id,
            @RequestBody ReserveRequest req) {

        String sagaId = req.sagaId() != null ? req.sagaId() : UUID.randomUUID().toString();
        String resId = req.reservationId() != null ? req.reservationId() : UUID.randomUUID().toString();

        SagaContracts.ReserveAircraftCommand cmd = new SagaContracts.ReserveAircraftCommand(
                UUID.randomUUID(), sagaId, resId, req.flightId(), id,
                req.startTime(), req.endTime(), principalProvider.getCurrentPrincipal()
        );

        String traceId = currentTraceId();
        String traceparent = currentTraceparent();
        SagaContracts.SagaReplyMessage reply =
                sagaService.handleReserve(cmd, principalProvider.getCurrentPrincipal(), traceId, traceparent);

        HttpStatus status = "RESERVED".equals(reply.status()) ? HttpStatus.CREATED : HttpStatus.CONFLICT;
        return ResponseEntity.status(status).body(reply);
    }

    @DeleteMapping("/aircraft/{id}/reservations/{reservationId}")
    public ResponseEntity<SagaContracts.SagaReplyMessage> releaseReservation(
            @PathVariable String id,
            @PathVariable String reservationId,
            @RequestParam(required = false) String sagaId,
            @RequestParam(required = false) String reason) {

        String effectiveSaga = sagaId != null ? sagaId : UUID.randomUUID().toString();
        SagaContracts.ReleaseAircraftReservationCommand cmd =
                new SagaContracts.ReleaseAircraftReservationCommand(
                        UUID.randomUUID(), effectiveSaga, reservationId, id,
                        reason != null ? reason : "MANUAL_RELEASE",
                        principalProvider.getCurrentPrincipal()
                );

        SagaContracts.SagaReplyMessage reply =
                sagaService.handleRelease(cmd, principalProvider.getCurrentPrincipal(), currentTraceId(), currentTraceparent());
        return ResponseEntity.ok(reply);
    }

    @PostMapping("/aircraft/{id}/ground")
    public ResponseEntity<StoredEvent> groundAircraft(
            @PathVariable String id,
            @RequestParam(required = false) Long expectedVersion,
            @RequestBody(required = false) ReasonRequest req) {

        String reason = (req != null && req.reason() != null) ? req.reason() : "GROUNDED";
        String principal = principalProvider.getCurrentPrincipal();
        String normalized = AircraftEventStoreService.normalizeId(id);

        if (expectedVersion != null) {
            AircraftAggregateState state = eventStoreService.loadCurrent(normalized);
            ensureExists(state, normalized);
            if (state.getVersion() != expectedVersion) {
                throw new ConcurrencyConflictException(
                        normalized, expectedVersion,
                        "Expected version " + expectedVersion + " but current is " + state.getVersion()
                );
            }
            return ResponseEntity.ok(eventStoreService.append(
                    state,
                    new AircraftDomainEvent.AircraftGrounded(normalized, reason),
                    principal, null, currentTraceId()
            ));
        }

        return ResponseEntity.ok(eventStoreService.appendWithRetry(
                normalized, principal, null, currentTraceId(), 5,
                state -> {
                    ensureExists(state, normalized);
                    return new AircraftDomainEvent.AircraftGrounded(normalized, reason);
                }
        ));
    }

    @PostMapping("/aircraft/{id}/return-to-service")
    public ResponseEntity<StoredEvent> returnToService(
            @PathVariable String id,
            @RequestParam(required = false) Long expectedVersion,
            @RequestBody(required = false) ReturnRequest req) {

        String notes = (req != null && req.notes() != null) ? req.notes() : "RETURNED_TO_SERVICE";
        String principal = principalProvider.getCurrentPrincipal();
        String normalized = AircraftEventStoreService.normalizeId(id);

        if (expectedVersion != null) {
            AircraftAggregateState state = eventStoreService.loadCurrent(normalized);
            ensureExists(state, normalized);
            if (state.getVersion() != expectedVersion) {
                throw new ConcurrencyConflictException(
                        normalized, expectedVersion,
                        "Expected version " + expectedVersion + " but current is " + state.getVersion()
                );
            }
            return ResponseEntity.ok(eventStoreService.append(
                    state,
                    new AircraftDomainEvent.AircraftReturnedToService(normalized, notes),
                    principal, null, currentTraceId()
            ));
        }

        return ResponseEntity.ok(eventStoreService.appendWithRetry(
                normalized, principal, null, currentTraceId(), 5,
                state -> {
                    ensureExists(state, normalized);
                    return new AircraftDomainEvent.AircraftReturnedToService(normalized, notes);
                }
        ));
    }

    @PostMapping("/admin/projections/rebuild")
    public ResponseEntity<java.util.Map<String, Object>> rebuildReadModels() {
        return ResponseEntity.ok(readModelRebuilder.rebuildAircraftReadModel());
    }

    private void ensureExists(AircraftAggregateState state, String id) {
        if (!state.isExists()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Aircraft not found: " + id);
        }
    }

    private Instant parseInstant(String raw) {
        try {
            return OffsetDateTime.parse(raw).toInstant();
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(
                    "Invalid ISO-8601 timestamp for 'at': " + raw + " (ex: 2026-12-24T10:30:00Z)"
            );
        }
    }

    private String currentTraceId() {
        Tracer tracer = tracerProvider.getIfAvailable();
        if (tracer != null && tracer.currentSpan() != null && tracer.currentSpan().context() != null) {
            return tracer.currentSpan().context().traceId();
        }
        return org.slf4j.MDC.get("traceId");
    }

    private String currentTraceparent() {
        Tracer tracer = tracerProvider.getIfAvailable();
        if (tracer == null) return null;
        Span span = tracer.currentSpan();
        if (span == null || span.context() == null) return null;
        return "00-" + span.context().traceId() + "-" + span.context().spanId() + "-01";
    }
}