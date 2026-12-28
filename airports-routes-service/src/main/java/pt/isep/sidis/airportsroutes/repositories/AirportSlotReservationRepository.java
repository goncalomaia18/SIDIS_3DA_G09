package pt.isep.sidis.airportsroutes.repositories;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import pt.isep.sidis.airportsroutes.domain.AirportSlotReservation;
import pt.isep.sidis.airportsroutes.domain.AirportSlotReservation.ReservationStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public interface AirportSlotReservationRepository extends JpaRepository<AirportSlotReservation, Long> {

    Optional<AirportSlotReservation> findBySagaId(String sagaId);

    long countByAirportIataAndSlotHourAndStatus(String airportIata, Instant slotHour, ReservationStatus status);

    List<AirportSlotReservation> findByAirportIataAndSlotHourAndStatus(String airportIata, Instant slotHour, ReservationStatus status);
}