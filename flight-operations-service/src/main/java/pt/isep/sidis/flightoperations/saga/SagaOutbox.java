package pt.isep.sidis.flightoperations.saga;

import jakarta.persistence.*;

import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "saga_outbox")
public class SagaOutbox {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private UUID sagaUuid;

    @Column(nullable = false)
    private String routingKey;

    @Lob
    @Column(nullable = false)
    private String payload;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private OutboxStatus status;

    @Column(nullable = false)
    private LocalDateTime createdAt;

    private LocalDateTime publishedAt;

    private String lastError;

    private Integer recoveryAttempts;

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

    protected SagaOutbox() {
    }

    public SagaOutbox(
            UUID sagaUuid,
            String routingKey,
            String payload) {

        this.sagaUuid = sagaUuid;
        this.routingKey = routingKey;
        this.payload = payload;
        this.status = OutboxStatus.PENDING;
        this.createdAt = LocalDateTime.now();
        this.recoveryAttempts = 0;
    }

    public void published() {

        status = OutboxStatus.PUBLISHED;
        publishedAt = LocalDateTime.now();
        lastError = null;
    }

    public void failed(String error) {

        status = OutboxStatus.PENDING;

        if (error == null) {
            lastError = "Unknown publishing error";
        } else {
            lastError = error.substring(
                    0, Math.min(error.length(), 255));
        }
    }

    public void requeueForRecovery() {

        if (status != OutboxStatus.PUBLISHED) {
            throw new IllegalStateException(
                    "Only published commands can be requeued");
        }

        status = OutboxStatus.PENDING;

        recoveryAttempts = getRecoveryAttempts() + 1;

        publishedAt = null;

        lastError = "Saga response timeout";
    }

    public Long getId() {
        return id;
    }

    public UUID getSagaUuid() {
        return sagaUuid;
    }

    public String getRoutingKey() {
        return routingKey;
    }

    public String getPayload() {
        return payload;
    }

    public OutboxStatus getStatus() {
        return status;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getPublishedAt() {
        return publishedAt;
    }

    public String getLastError() {
        return lastError;
    }

    public int getRecoveryAttempts() {

        return recoveryAttempts == null
                ? 0
                : recoveryAttempts;
    }

    public enum OutboxStatus {
        PENDING,
        PUBLISHED
    }
}