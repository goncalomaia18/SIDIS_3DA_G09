package pt.isep.sidis.flightoperations.application.dto;

import pt.isep.sidis.flightoperations.domain.ScheduledFlight;

import java.time.format.DateTimeFormatter;

/** Representação v3 (variante A1): o identificador é o designador do voo. */
public record FlightV3DTO(String flightDesignator, String routeId, String registrationNumber,
                          String scheduledDateTime, String status) {

    public static String designator(ScheduledFlight flight) {
        return "G9%04d-%s".formatted(flight.getPk(),
                flight.getScheduledDateTime().format(DateTimeFormatter.BASIC_ISO_DATE));
    }

    public static FlightV3DTO from(ScheduledFlight flight) {
        return new FlightV3DTO(designator(flight), flight.getRouteId(),
                flight.getAircraftRegistrationNumber(),
                flight.getScheduledDateTime().toString(), flight.getStatus().name());
    }
}