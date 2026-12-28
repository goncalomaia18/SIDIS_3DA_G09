package pt.isep.sidis.aircraftmaintenance.eventsourcing;

import pt.isep.sidis.aircraftmaintenance.domain.AircraftStatus;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class AircraftAggregateState {

    public static final Duration MINIMUM_TURNAROUND = Duration.ofMinutes(39);

    private String registrationNumber;
    private String modelName;
    private AircraftStatus status;
    private LocalDate manufacturingDate;
    private Integer seatingCapacity;
    private String modelPhotoUrl;
    private String features;
    private String engineType;
    private long version;
    private boolean exists;

    private final Map<String, ReservationWindow> reservations = new LinkedHashMap<>();
    private final Map<String, MaintenanceWindow> maintenances = new LinkedHashMap<>();

    public record ReservationWindow(
            String reservationId,
            String sagaId,
            String flightId,
            Instant startTime,
            Instant endTime
    ) {}

    public record MaintenanceWindow(
            String maintenanceId,
            String templateName,
            String description,
            String componentCategory,
            Instant startTime,
            Instant endTime,
            Integer expectedDurationHours,
            Double cost,
            String status
    ) {}

    public record SnapshotData(
            String registrationNumber,
            String modelName,
            String status,
            LocalDate manufacturingDate,
            Integer seatingCapacity,
            String modelPhotoUrl,
            String features,
            String engineType,
            List<ReservationWindow> reservations,
            List<MaintenanceWindow> maintenances
    ) {}

    public record StateView(
            String registrationNumber,
            String modelName,
            String status,
            LocalDate manufacturingDate,
            Integer seatingCapacity,
            String modelPhotoUrl,
            String features,
            String engineType,
            long version,
            Instant asOf,
            List<ReservationWindow> activeReservations,
            List<MaintenanceWindow> recordedMaintenances
    ) {}

    private AircraftAggregateState(String registrationNumber) {
        this.registrationNumber = registrationNumber;
        this.version = 0L;
        this.exists = false;
    }

    public static AircraftAggregateState empty(String registrationNumber) {
        return new AircraftAggregateState(registrationNumber);
    }

    public static AircraftAggregateState fromSnapshot(SnapshotData data, long snapshotVersion) {
        AircraftAggregateState state = new AircraftAggregateState(data.registrationNumber());
        state.modelName = data.modelName();
        state.status = data.status() != null ? AircraftStatus.valueOf(data.status()) : AircraftStatus.ACTIVE;
        state.manufacturingDate = data.manufacturingDate();
        state.seatingCapacity = data.seatingCapacity();
        state.modelPhotoUrl = data.modelPhotoUrl();
        state.features = data.features();
        state.engineType = data.engineType();
        state.version = snapshotVersion;
        state.exists = true;
        if (data.reservations() != null) {
            for (ReservationWindow r : data.reservations()) {
                state.reservations.put(r.reservationId(), r);
            }
        }
        if (data.maintenances() != null) {
            for (MaintenanceWindow m : data.maintenances()) {
                state.maintenances.put(m.maintenanceId(), m);
            }
        }
        return state;
    }

    public SnapshotData toSnapshotData() {
        return new SnapshotData(
                registrationNumber,
                modelName,
                status != null ? status.name() : AircraftStatus.ACTIVE.name(),
                manufacturingDate,
                seatingCapacity,
                modelPhotoUrl,
                features,
                engineType,
                List.copyOf(reservations.values()),
                List.copyOf(maintenances.values())
        );
    }

    public StateView toStateView(Instant asOf) {
        return new StateView(
                registrationNumber,
                modelName,
                status != null ? status.name() : null,
                manufacturingDate,
                seatingCapacity,
                modelPhotoUrl,
                features,
                engineType,
                version,
                asOf,
                List.copyOf(reservations.values()),
                List.copyOf(maintenances.values())
        );
    }

    public void apply(AircraftDomainEvent event, long eventVersion) {
        if (event instanceof AircraftDomainEvent.AircraftRegistered e) {
            this.registrationNumber = e.registrationNumber();
            this.modelName = e.modelName();
            this.status = AircraftStatus.ACTIVE;
            this.manufacturingDate = e.manufacturingDate();
            this.seatingCapacity = e.seatingCapacity();
            this.modelPhotoUrl = e.modelPhotoUrl();
            this.features = e.features();
            this.engineType = e.engineType();
            this.exists = true;
        } else if (event instanceof AircraftDomainEvent.AircraftReserved e) {
            this.reservations.put(e.reservationId(), new ReservationWindow(
                    e.reservationId(), e.sagaId(), e.flightId(), e.startTime(), e.endTime()
            ));
        } else if (event instanceof AircraftDomainEvent.ReservationReleased e) {
            this.reservations.remove(e.reservationId());
        } else if (event instanceof AircraftDomainEvent.MaintenanceRecorded e) {
            this.maintenances.put(e.maintenanceId(), new MaintenanceWindow(
                    e.maintenanceId(), e.templateName(), e.description(), e.componentCategory(),
                    e.startTime(), e.endTime(), e.expectedDurationHours(), e.cost(),
                    e.status() != null ? e.status() : "SCHEDULED"
            ));
        } else if (event instanceof AircraftDomainEvent.AircraftGrounded) {
            this.status = AircraftStatus.GROUNDED;
        } else if (event instanceof AircraftDomainEvent.AircraftReturnedToService) {
            this.status = AircraftStatus.ACTIVE;
        }
        this.version = eventVersion;
    }

    public void validateCanReserve(String reservationId, Instant reqStart, Instant reqEnd) {
        if (!exists) {
            throw new DomainRuleViolationException(
                    "AIRCRAFT_NOT_FOUND",
                    "Aircraft not found in Event Store: " + registrationNumber
            );
        }
        if (status != AircraftStatus.ACTIVE) {
            throw new DomainRuleViolationException(
                    "AIRCRAFT_UNAVAILABLE",
                    "Aircraft " + registrationNumber + " is not ACTIVE (current status: " + status + ")"
            );
        }
        if (reqStart == null || reqEnd == null || !reqEnd.isAfter(reqStart)) {
            throw new DomainRuleViolationException(
                    "INVALID_TIME_WINDOW",
                    "Reservation endTime must be strictly after startTime."
            );
        }
        if (reservations.containsKey(reservationId)) {
            throw new DomainRuleViolationException(
                    "RESERVATION_ALREADY_EXISTS",
                    "Reservation ID already active: " + reservationId
            );
        }

        // 1) Verifica manutenções previstas (sobreposição + turnaround 39 min)
        for (MaintenanceWindow m : maintenances.values()) {
            if ("COMPLETED".equalsIgnoreCase(m.status())) {
                continue;
            }
            if (isOverlapping(reqStart, reqEnd, m.startTime(), m.endTime())) {
                throw new DomainRuleViolationException(
                        "MAINTENANCE_CONFLICT",
                        "Overlaps scheduled maintenance " + m.maintenanceId()
                                + " [" + m.startTime() + " - " + m.endTime() + "]"
                );
            }
            if (violatesTurnaround(reqStart, reqEnd, m.startTime(), m.endTime())) {
                throw new DomainRuleViolationException(
                        "MAINTENANCE_TURNAROUND_CONFLICT",
                        "Insufficient turnaround (< 39 min) relative to maintenance "
                                + m.maintenanceId() + " [" + m.startTime() + " - " + m.endTime() + "]"
                );
            }
        }

        // 2) Verifica outras reservas ativas (sobreposição + turnaround 39 min)
        for (ReservationWindow r : reservations.values()) {
            if (isOverlapping(reqStart, reqEnd, r.startTime(), r.endTime())) {
                throw new DomainRuleViolationException(
                        "OVERLAPPING_RESERVATION",
                        "Overlaps existing reservation " + r.reservationId()
                                + " (flight " + r.flightId() + ") [" + r.startTime() + " - " + r.endTime() + "]"
                );
            }
            if (violatesTurnaround(reqStart, reqEnd, r.startTime(), r.endTime())) {
                throw new DomainRuleViolationException(
                        "INSUFFICIENT_TURNAROUND",
                        "Minimum turnaround of 39 minutes violated relative to reservation "
                                + r.reservationId() + " [" + r.startTime() + " - " + r.endTime() + "]"
                );
            }
        }
    }

    private boolean isOverlapping(Instant startA, Instant endA, Instant startB, Instant endB) {
        return startA.isBefore(endB) && startB.isBefore(endA);
    }

    private boolean violatesTurnaround(Instant startA, Instant endA, Instant startB, Instant endB) {
        return startA.isBefore(endB.plus(MINIMUM_TURNAROUND))
                && startB.isBefore(endA.plus(MINIMUM_TURNAROUND));
    }

    public boolean hasReservation(String reservationId) {
        return reservations.containsKey(reservationId);
    }

    public String getRegistrationNumber() { return registrationNumber; }
    public String getModelName() { return modelName; }
    public AircraftStatus getStatus() { return status; }
    public LocalDate getManufacturingDate() { return manufacturingDate; }
    public Integer getSeatingCapacity() { return seatingCapacity; }
    public String getModelPhotoUrl() { return modelPhotoUrl; }
    public String getFeatures() { return features; }
    public String getEngineType() { return engineType; }
    public long getVersion() { return version; }
    public boolean isExists() { return exists; }
    public Map<String, ReservationWindow> getReservations() { return Map.copyOf(reservations); }
    public Map<String, MaintenanceWindow> getMaintenances() { return Map.copyOf(maintenances); }
}