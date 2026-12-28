package pt.isep.sidis.airportsroutes.repositories;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import pt.isep.sidis.airportsroutes.domain.ProcessedSagaMessage;

@Repository
public interface ProcessedSagaMessageRepository extends JpaRepository<ProcessedSagaMessage, String> {
}