package pt.isep.sidis.flightoperations.saga;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SagaOutboxRepository
        extends JpaRepository<SagaOutbox, Long> {

    List<SagaOutbox> findByStatus(
            SagaOutbox.OutboxStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<SagaOutbox> findTop10ByStatusOrderByIdAsc(
            SagaOutbox.OutboxStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<SagaOutbox>
    findFirstBySagaUuidAndRoutingKeyOrderByIdDesc(
            UUID sagaUuid,
            String routingKey);
}