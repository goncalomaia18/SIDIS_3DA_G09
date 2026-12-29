package pt.isep.sidis.flightoperations.api;

import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import pt.isep.sidis.flightoperations.application.commands.ScheduledFlightCommandHandler;
import pt.isep.sidis.flightoperations.application.dto.CreateScheduledFlightDTO;
import pt.isep.sidis.flightoperations.application.dto.FlightV3DTO;
import pt.isep.sidis.flightoperations.application.dto.ScheduledFlightViewDTO;
import pt.isep.sidis.flightoperations.domain.ScheduledFlight;
import pt.isep.sidis.flightoperations.repositories.ScheduledFlightRepository;

import java.security.Principal;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@RestController
public class ScheduledFlightVersionController {

    // Plano de descontinuação da v2: deprecada em 29-12-2026, removida a 31-12-2027.
    private static final String DEPRECATION = "@1798502400";
    private static final String SUNSET = "Fri, 31 Dec 2027 23:59:59 GMT";

    private static final Pattern DESIGNATOR = Pattern.compile("G9(\\d{4,18})-\\d{8}");

    private final ScheduledFlightCommandHandler commandHandler;
    private final ScheduledFlightRepository repository;

    public ScheduledFlightVersionController(ScheduledFlightCommandHandler commandHandler,
                                            ScheduledFlightRepository repository) {
        this.commandHandler = commandHandler;
        this.repository = repository;
    }

    @PostMapping("/api/v2/scheduled-flights")
    public ResponseEntity<ScheduledFlightViewDTO> scheduleV2(
            @Valid @RequestBody CreateScheduledFlightDTO dto, Principal principal) {
        ScheduledFlightViewDTO result = schedule(dto, principal);
        return new ResponseEntity<>(result, deprecationHeaders(), HttpStatus.ACCEPTED);
    }

    @GetMapping("/api/v2/scheduled-flights/{id}")
    public ResponseEntity<ScheduledFlightViewDTO> getV2(@PathVariable UUID id) {
        return repository.findByFlightUuid(id)
                .map(flight -> new ResponseEntity<>(new ScheduledFlightViewDTO(
                        flight.getFlightUuid(),
                        flight.getRouteId(),
                        flight.getAircraftRegistrationNumber(),
                        flight.getScheduledDateTime().toString(),
                        flight.getStatus().name()), deprecationHeaders(), HttpStatus.OK))
                .orElseGet(() -> new ResponseEntity<>(deprecationHeaders(), HttpStatus.NOT_FOUND));
    }

    @PostMapping("/api/v3/scheduled-flights")
    public ResponseEntity<FlightV3DTO> scheduleV3(
            @Valid @RequestBody CreateScheduledFlightDTO dto, Principal principal) {
        UUID id = schedule(dto, principal).id();
        ScheduledFlight flight = repository.findByFlightUuid(id).orElseThrow();
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(FlightV3DTO.from(flight));
    }

    @GetMapping("/api/v3/scheduled-flights/{flightDesignator}")
    public ResponseEntity<FlightV3DTO> getV3(@PathVariable String flightDesignator) {
        return findByDesignator(flightDesignator)
                .map(flight -> ResponseEntity.ok(FlightV3DTO.from(flight)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    private Optional<ScheduledFlight> findByDesignator(String designator) {
        Matcher matcher = DESIGNATOR.matcher(designator);
        if (!matcher.matches()) {
            return Optional.empty();
        }
        return repository.findById(Long.parseLong(matcher.group(1)))
                .filter(flight -> FlightV3DTO.designator(flight).equals(designator));
    }

    private ScheduledFlightViewDTO schedule(CreateScheduledFlightDTO dto, Principal principal) {
        return commandHandler.scheduleFlight(
                dto, principal == null ? "anonymous" : principal.getName());
    }

    private static HttpHeaders deprecationHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.add("Deprecation", DEPRECATION);
        headers.add("Sunset", SUNSET);
        headers.add("Link", "</api/v3/scheduled-flights>; rel=\"successor-version\"");
        return headers;
    }
}