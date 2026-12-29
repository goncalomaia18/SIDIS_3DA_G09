package pt.isep.sidis.flightoperations.saga;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

@Component
public class SagaRecovery {

    private static final Logger logger =
            LoggerFactory.getLogger(SagaRecovery.class);

    private final SagaOutboxPublisher outboxPublisher;
    private final SagaInstanceRepository sagaRepository;
    private final SagaOutboxRepository outboxRepository;

    @Value("${sidis.saga.response-timeout-ms:30000}")
    private long responseTimeoutMs = 30000;

    @Value("${sidis.saga.recovery-max-retries:1}")
    private int maxRecoveryRetries = 1;

    public SagaRecovery(
            SagaOutboxPublisher outboxPublisher,
            SagaInstanceRepository sagaRepository,
            SagaOutboxRepository outboxRepository) {

        this.outboxPublisher = outboxPublisher;
        this.sagaRepository = sagaRepository;
        this.outboxRepository = outboxRepository;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverOutboxCommands() {

        logger.info("Recovering pending Saga Outbox commands");

        outboxPublisher.publishPending();
    }

    @Scheduled(
            fixedDelayString =
                    "${sidis.saga.recovery-delay-ms:10000}")
    @Transactional
    public void recoverStalledSagas() {

        LocalDateTime cutoff = LocalDateTime.now()
                .minus(Duration.ofMillis(responseTimeoutMs));

        List<SagaStatus> recoverableStatuses = List.of(
                SagaStatus.WAITING_T2,
                SagaStatus.WAITING_T3,
                SagaStatus.COMPENSATING_T2);

        List<SagaInstance> stalledSagas =
                sagaRepository.findByStatusInAndUpdatedAtBefore(
                        recoverableStatuses,
                        cutoff);

        for (SagaInstance saga : stalledSagas) {

            String routingKey = getRoutingKey(
                    saga.getStatus());

            if (routingKey == null) {
                continue;
            }

            outboxRepository
                    .findFirstBySagaUuidAndRoutingKeyOrderByIdDesc(
                            saga.getSagaUuid(),
                            routingKey)
                    .ifPresent(entry ->
                            recoverCommand(saga, entry, cutoff));
        }
    }

    private void recoverCommand(
            SagaInstance saga,
            SagaOutbox entry,
            LocalDateTime cutoff) {

        // Pending commands are already handled by the Outbox publisher.
        if (entry.getStatus() !=
                SagaOutbox.OutboxStatus.PUBLISHED) {
            return;
        }

        // Wait until the response deadline has elapsed.
        if (entry.getPublishedAt() == null ||
                entry.getPublishedAt().isAfter(cutoff)) {
            return;
        }

        // Do not retry indefinitely.
        if (entry.getRecoveryAttempts() >=
                maxRecoveryRetries) {

            logger.warn(
                    "Saga {} remains in {} after exhausting recovery retries",
                    saga.getSagaUuid(),
                    saga.getStatus());

            return;
        }

        // Requeue the original command, preserving its message identity.
        entry.requeueForRecovery();

        logger.warn(
                "Recovering Saga {} in state {}. Recovery attempt {}",
                saga.getSagaUuid(),
                saga.getStatus(),
                entry.getRecoveryAttempts());
    }

    private String getRoutingKey(SagaStatus status) {

        return switch (status) {

            case WAITING_T2 ->
                    SagaMessages.T2_RESERVE;

            case WAITING_T3 ->
                    SagaMessages.T3_RESERVE;

            case COMPENSATING_T2 ->
                    SagaMessages.T2_COMPENSATE;

            default -> null;
        };
    }
}