package pt.isep.sidis.flightoperations.saga;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SagaInstanceRepository
        extends JpaRepository<SagaInstance, Long> {

    Optional<SagaInstance> findBySagaUuid(UUID sagaUuid);

    Optional<SagaInstance> findByFlightUuid(UUID flightUuid);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<SagaInstance> findByStatusInAndUpdatedAtBefore(
            List<SagaStatus> statuses,
            LocalDateTime cutoff);
}