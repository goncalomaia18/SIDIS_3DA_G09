package pt.isep.sidis.airportsroutes.api;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import pt.isep.sidis.airportsroutes.domain.Airport;
import pt.isep.sidis.airportsroutes.repositories.AirportRepository;

import java.time.LocalTime;
import java.util.Map;

@RestController
@RequestMapping("/api/v3/airports")
public class AirportV3Controller {

    private final AirportRepository airportRepository;

    public AirportV3Controller(AirportRepository airportRepository) {
        this.airportRepository = airportRepository;
    }

    public record ConfigureCurfewRequest(LocalTime curfewStart, LocalTime curfewEnd) {}
    public record ConfigureSlotCapacityRequest(Integer hourlySlotCapacity) {}

    @PatchMapping("/{iataCode}/curfew")
    public ResponseEntity<?> configureNightCurfew(
            @PathVariable String iataCode,
            @RequestBody ConfigureCurfewRequest request) {

        return airportRepository.findByIataCodeString(iataCode.toUpperCase())
                .map(airport -> {
                    airport.configureNightCurfew(request.curfewStart(), request.curfewEnd());
                    Airport saved = airportRepository.save(airport);
                    return ResponseEntity.ok(Map.of(
                            "iataCode", saved.getIataCode().toString(),
                            "timezone", saved.getTimezone(),
                            "curfewStart", saved.getCurfewStart() != null ? saved.getCurfewStart().toString() : "NONE",
                            "curfewEnd", saved.getCurfewEnd() != null ? saved.getCurfewEnd().toString() : "NONE"
                    ));
                })
                .orElse(ResponseEntity.notFound().build());
    }

    @PatchMapping("/{iataCode}/slot-capacity")
    public ResponseEntity<?> configureSlotCapacity(
            @PathVariable String iataCode,
            @RequestBody ConfigureSlotCapacityRequest request) {

        return airportRepository.findByIataCodeString(iataCode.toUpperCase())
                .map(airport -> {
                    airport.updateHourlySlotCapacity(request.hourlySlotCapacity());
                    Airport saved = airportRepository.save(airport);
                    return ResponseEntity.ok(Map.of(
                            "iataCode", saved.getIataCode().toString(),
                            "hourlySlotCapacity", saved.getHourlySlotCapacity()
                    ));
                })
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/{iataCode}/operational-config")
    public ResponseEntity<?> getOperationalConfig(@PathVariable String iataCode) {
        return airportRepository.findByIataCodeString(iataCode.toUpperCase())
                .map(airport -> ResponseEntity.ok(Map.of(
                        "iataCode", airport.getIataCode().toString(),
                        "timezone", airport.getTimezone(),
                        "hourlySlotCapacity", airport.getHourlySlotCapacity(),
                        "certifiedCategories", airport.getCertifiedCategories(),
                        "curfewStart", airport.getCurfewStart() != null ? airport.getCurfewStart().toString() : "NONE",
                        "curfewEnd", airport.getCurfewEnd() != null ? airport.getCurfewEnd().toString() : "NONE"
                )))
                .orElse(ResponseEntity.notFound().build());
    }
}