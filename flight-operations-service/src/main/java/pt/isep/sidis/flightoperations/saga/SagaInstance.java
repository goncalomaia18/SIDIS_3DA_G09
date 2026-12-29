package pt.isep.sidis.flightoperations.saga;

import jakarta.persistence.*;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

@Entity
@Table(name = "saga_instances")
public class SagaInstance {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long pk;

    @Column(nullable = false, unique = true, updatable = false)
    private UUID sagaUuid;

    @Column(nullable = false, unique = true, updatable = false)
    private UUID flightUuid;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private SagaStatus status;

    @Column(nullable = false)
    private String routeId;

    @Column(nullable = false)
    private String aircraftRegistrationNumber;

    @Column(nullable = false)
    private LocalDateTime scheduledDateTime;

    @Column(updatable = false)
    private String principal;

    @Column(nullable = false)
    private boolean t2Reserved;

    @Column(nullable = false)
    private boolean t3Reserved;

    @Version
    private Long version;

    @Column(nullable = false)
    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    @Column(length = 512)
    private String failureReason;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(
            name = "saga_processed_messages",
            joinColumns = @JoinColumn(name = "saga_pk"),
            uniqueConstraints = @UniqueConstraint(
                    columnNames = {"saga_pk", "message_id"}))
    @Column(name = "message_id", nullable = false)
    private Set<String> processedMessageIds = new HashSet<>();

    @Column(length = 128)
    private String traceParent;

    @Column(length = 512)
    private String traceState;

    void setTraceContext(SagaTraceContext context) {
        this.traceParent = context.traceParent();
        this.traceState = context.traceState();
    }

    SagaTraceContext traceContext() {
        return new SagaTraceContext(traceParent, traceState);
    }

    protected SagaInstance() {
    }

    // Maintains compatibility with existing code and tests.
    public SagaInstance(
            UUID flightUuid,
            String routeId,
            String aircraftRegistrationNumber,
            LocalDateTime scheduledDateTime) {

        this(
                flightUuid,
                routeId,
                aircraftRegistrationNumber,
                scheduledDateTime,
                "system");
    }

    public SagaInstance(
            UUID flightUuid,
            String routeId,
            String aircraftRegistrationNumber,
            LocalDateTime scheduledDateTime,
            String principal) {

        if (principal == null || principal.isBlank()) {
            throw new IllegalArgumentException(
                    "Saga principal must not be empty");
        }

        this.sagaUuid = UUID.randomUUID();
        this.flightUuid = flightUuid;
        this.routeId = routeId;
        this.aircraftRegistrationNumber =
                aircraftRegistrationNumber;

        this.scheduledDateTime = scheduledDateTime;
        this.principal = principal;
        this.status = SagaStatus.STARTED;
        this.createdAt = LocalDateTime.now();
        this.updatedAt = this.createdAt;
        this.t2Reserved = false;
        this.t3Reserved = false;
    }

    public boolean hasProcessed(String messageId) {

        return messageId != null &&
                processedMessageIds.contains(messageId);
    }

    public boolean markProcessed(String messageId) {

        if (messageId == null ||
                messageId.isBlank() ||
                processedMessageIds.contains(messageId)) {
            return false;
        }

        processedMessageIds.add(messageId);

        updatedAt = LocalDateTime.now();

        return true;
    }

    public void waitingT2() {

        require(SagaStatus.STARTED);

        status = SagaStatus.WAITING_T2;
        updatedAt = LocalDateTime.now();
    }

    public void t2Accepted() {

        require(SagaStatus.WAITING_T2);

        t2Reserved = true;
        status = SagaStatus.WAITING_T3;
        updatedAt = LocalDateTime.now();
    }

    public void t2Rejected() {

        require(SagaStatus.WAITING_T2);

        status = SagaStatus.COMPENSATING_T1;
        updatedAt = LocalDateTime.now();
    }

    public void t3Accepted() {

        require(SagaStatus.WAITING_T3);

        t3Reserved = true;
        status = SagaStatus.COMPLETED;
        updatedAt = LocalDateTime.now();
    }

    public void t3Rejected() {

        require(SagaStatus.WAITING_T3);

        status = SagaStatus.COMPENSATING_T2;
        updatedAt = LocalDateTime.now();
    }

    public void t2Released() {

        require(SagaStatus.COMPENSATING_T2);

        t2Reserved = false;
        status = SagaStatus.COMPENSATING_T1;
        updatedAt = LocalDateTime.now();
    }

    public void compensationFailed(String reason) {

        require(SagaStatus.COMPENSATING_T2);

        status = SagaStatus.FAILED;

        failureReason = reason == null
                ? "Slot release failed"
                : reason.substring(
                0, Math.min(reason.length(), 512));

        updatedAt = LocalDateTime.now();
    }

    public void compensated() {

        require(SagaStatus.COMPENSATING_T1);

        if (t2Reserved || t3Reserved) {
            throw new IllegalStateException(
                    "Cannot complete compensation while reservations exist");
        }

        status = SagaStatus.COMPENSATED;
        updatedAt = LocalDateTime.now();
    }

    private void require(SagaStatus expected) {

        if (status != expected) {
            throw new IllegalStateException(
                    "Invalid saga transition: " + status +
                            " (expected " + expected + ")");
        }
    }

    public UUID getSagaUuid() {
        return sagaUuid;
    }

    public UUID getFlightUuid() {
        return flightUuid;
    }

    public SagaStatus getStatus() {
        return status;
    }

    public String getRouteId() {
        return routeId;
    }

    public String getAircraftRegistrationNumber() {
        return aircraftRegistrationNumber;
    }

    public LocalDateTime getScheduledDateTime() {
        return scheduledDateTime;
    }

    public String getPrincipal() {
        return principal == null ? "system" : principal;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public boolean isT2Reserved() {
        return t2Reserved;
    }

    public boolean isT3Reserved() {
        return t3Reserved;
    }

    public String getFailureReason() {
        return failureReason;
    }
}