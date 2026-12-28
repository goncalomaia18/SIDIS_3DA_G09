package pt.isep.sidis.airportsroutes.domain;

import jakarta.persistence.*;
import org.springframework.util.Assert;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

@Entity
@Table(
        name = "airport_slot_reservations",
        indexes = {
                @Index(name = "idx_slot_airport_hour_status", columnList = "airport_iata, slot_hour, status")
        }
)
public class AirportSlotReservation {

    public enum ReservationStatus {
        RESERVED,
        RELEASED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version
    private Long version;

    @Column(name = "saga_id", unique = true, nullable = false)
    private String sagaId;

    @Column(name = "flight_id", nullable = false)
    private String flightId;

    @Column(name = "route_id", nullable = false)
    private String routeId;

    @Column(name = "airport_iata", length = 3, nullable = false)
    private String airportIata;

    @Column(name = "departure_time", nullable = false)
    private Instant departureTime;

    @Column(name = "slot_hour", nullable = false)
    private Instant slotHour;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private ReservationStatus status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "released_at")
    private Instant releasedAt;

    protected AirportSlotReservation() {}

    public AirportSlotReservation(String sagaId, String flightId, String routeId, String airportIata, Instant departureTime) {
        Assert.hasText(sagaId, "Saga ID is mandatory.");
        Assert.hasText(flightId, "Flight ID is mandatory.");
        Assert.hasText(routeId, "Route ID is mandatory.");
        Assert.hasText(airportIata, "Airport IATA is mandatory.");
        Assert.notNull(departureTime, "Departure time is mandatory.");

        this.sagaId = sagaId;
        this.flightId = flightId;
        this.routeId = routeId;
        this.airportIata = airportIata.trim().toUpperCase();
        this.departureTime = departureTime;
        this.slotHour = departureTime.truncatedTo(ChronoUnit.HOURS);
        this.status = ReservationStatus.RESERVED;
        this.createdAt = Instant.now();
    }

    public boolean release() {
        if (this.status == ReservationStatus.RELEASED) {
            return false; // Já estava libertado (idempotente)
        }
        this.status = ReservationStatus.RELEASED;
        this.releasedAt = Instant.now();
        return true;
    }

    public Long getId() { return id; }
    public String getSagaId() { return sagaId; }
    public String getFlightId() { return flightId; }
    public String getRouteId() { return routeId; }
    public String getAirportIata() { return airportIata; }
    public Instant getDepartureTime() { return departureTime; }
    public Instant getSlotHour() { return slotHour; }
    public ReservationStatus getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getReleasedAt() { return releasedAt; }
}