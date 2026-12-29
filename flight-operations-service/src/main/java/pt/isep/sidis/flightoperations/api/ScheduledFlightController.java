
package pt.isep.sidis.flightoperations.api;

import jakarta.validation.Valid;
import org.springframework.hateoas.CollectionModel;
import org.springframework.hateoas.EntityModel;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import pt.isep.sidis.flightoperations.application.commands.ScheduledFlightCommandHandler;
import pt.isep.sidis.flightoperations.application.queries.ScheduledFlightQueryHandler;
import pt.isep.sidis.flightoperations.application.dto.CreateScheduledFlightDTO;
import pt.isep.sidis.flightoperations.application.dto.ScheduledFlightViewDTO;
import pt.isep.sidis.flightoperations.client.AirportsRoutesAvailability;

import java.util.List;
import java.security.Principal;
import java.util.stream.Collectors;

import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.linkTo;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.methodOn;

@RestController
@RequestMapping("/api/scheduled-flights")
public class ScheduledFlightController {

    private final ScheduledFlightCommandHandler commandHandler;
    private final ScheduledFlightQueryHandler queryHandler;
    private final AirportsRoutesAvailability airportsRoutesAvailability;

    public ScheduledFlightController(
            ScheduledFlightCommandHandler commandHandler,
            ScheduledFlightQueryHandler queryHandler,
            AirportsRoutesAvailability airportsRoutesAvailability) {

        this.commandHandler = commandHandler;
        this.queryHandler = queryHandler;
        this.airportsRoutesAvailability = airportsRoutesAvailability;
    }

    @PostMapping
    public ResponseEntity<EntityModel<ScheduledFlightViewDTO>> scheduleFlight(
            @Valid @RequestBody CreateScheduledFlightDTO dto,
            Principal principal) {

        String principalName = principal == null ? "anonymous" : principal.getName();
        ScheduledFlightViewDTO created =
                commandHandler.scheduleFlight(dto, principalName);

        EntityModel<ScheduledFlightViewDTO> resource =
                EntityModel.of(created);

        resource.add(
                linkTo(methodOn(ScheduledFlightController.class)
                        .getFlightsByAircraft(dto.registrationNumber()))
                        .withRel("aircraft-flights")
        );

        return ResponseEntity
                .status(HttpStatus.CREATED)
                .body(resource);
    }

    @GetMapping("/aircraft/{registrationNumber}")
    public ResponseEntity<CollectionModel<EntityModel<ScheduledFlightViewDTO>>>
    getFlightsByAircraft(@PathVariable String registrationNumber) {

        boolean stale = !airportsRoutesAvailability.isAvailable();
        HttpHeaders freshness = freshnessHeaders(stale);
        List<ScheduledFlightViewDTO> flights = stale
                ? queryHandler.getCachedFlightsByAircraft(registrationNumber)
                : queryHandler.getScheduledFlightsByAircraft(registrationNumber);

        if (flights.isEmpty()) {
            return ResponseEntity.noContent().headers(freshness).build();
        }

        List<EntityModel<ScheduledFlightViewDTO>> resources =
                flights.stream()
                        .map(dto -> EntityModel.of(
                                dto,
                                linkTo(methodOn(ScheduledFlightController.class)
                                        .getFlightsByAircraft(registrationNumber))
                                        .withSelfRel()
                        ))
                        .collect(Collectors.toList());

        return ResponseEntity.ok().headers(freshness).body(
                CollectionModel.of(
                        resources,
                        linkTo(methodOn(ScheduledFlightController.class)
                                .getFlightsByAircraft(registrationNumber))
                                .withSelfRel()
                )
        );
    }

    /* US229 - As a Backoffice Operator, I want to generate
       flight utilization reports showing which routes
       are most frequently flown. */
    @GetMapping("/route-utilization")
    public ResponseEntity<?> getRouteUtilizationReport() {

        boolean stale = !airportsRoutesAvailability.isAvailable();
        HttpHeaders freshness = freshnessHeaders(stale);
        var report = queryHandler.getRouteUtilizationReport();

        if (report == null) {
            return ResponseEntity.noContent().headers(freshness).build();
        }

        return ResponseEntity.ok().headers(freshness).body(report);
    }


    private static HttpHeaders freshnessHeaders(boolean stale) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Data-Stale", Boolean.toString(stale));
        headers.set("X-Airports-Routes-Available", Boolean.toString(!stale));
        if (stale) {
            headers.set("X-Data-Source", "local-persisted-data");
        }
        return headers;
    }

    @GetMapping("/local/aircraft/{registrationNumber}")
    public ResponseEntity<List<ScheduledFlightViewDTO>>
    getLocalFlightsByAircraft(@PathVariable String registrationNumber) {

        return ResponseEntity.ok(
                queryHandler.getLocalFlightsByAircraft(registrationNumber)
        );
    }
}
