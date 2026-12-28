package pt.isep.sidis.flightoperations.api;

import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import pt.isep.sidis.flightoperations.application.commands.ScheduledFlightCommandHandler;
import pt.isep.sidis.flightoperations.application.dto.CreateScheduledFlightDTO;
import pt.isep.sidis.flightoperations.application.dto.ScheduledFlightViewDTO;

import java.security.Principal;

@RestController
public class ScheduledFlightVersionController {
    private final ScheduledFlightCommandHandler commandHandler;

    public ScheduledFlightVersionController(ScheduledFlightCommandHandler commandHandler) {
        this.commandHandler = commandHandler;
    }

    @PostMapping("/api/v2/scheduled-flights")
    public ResponseEntity<ScheduledFlightViewDTO> scheduleV2(
            @Valid @RequestBody CreateScheduledFlightDTO dto, Principal principal) {
        ScheduledFlightViewDTO result = commandHandler.scheduleFlight(
                dto, principal == null ? "anonymous" : principal.getName());
        HttpHeaders headers = new HttpHeaders();
        headers.add("Deprecation", "true");
        headers.add("Sunset", "Sat, 31 Dec 2027 23:59:59 GMT");
        return new ResponseEntity<>(result, headers, HttpStatus.ACCEPTED);
    }

    @PostMapping("/api/v3/scheduled-flights")
    public ResponseEntity<ScheduledFlightViewDTO> scheduleV3(
            @Valid @RequestBody CreateScheduledFlightDTO dto, Principal principal) {
        ScheduledFlightViewDTO result = commandHandler.scheduleFlight(
                dto, principal == null ? "anonymous" : principal.getName());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(result);
    }
}
