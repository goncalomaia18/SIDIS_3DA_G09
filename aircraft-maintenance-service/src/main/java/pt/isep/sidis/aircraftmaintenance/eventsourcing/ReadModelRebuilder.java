package pt.isep.sidis.aircraftmaintenance.eventsourcing;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import pt.isep.sidis.aircraftmaintenance.readmodel.AircraftReadModel;
import pt.isep.sidis.aircraftmaintenance.repositories.AircraftReadRepository;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class ReadModelRebuilder {

    private static final Logger log = LoggerFactory.getLogger(ReadModelRebuilder.class);

    private final AircraftEventStoreService eventStoreService;
    private final AircraftReadRepository aircraftReadRepository;

    public ReadModelRebuilder(
            AircraftEventStoreService eventStoreService,
            AircraftReadRepository aircraftReadRepository) {
        this.eventStoreService = eventStoreService;
        this.aircraftReadRepository = aircraftReadRepository;
    }

    @Transactional
    public Map<String, Object> rebuildAircraftReadModel() {
        long start = System.currentTimeMillis();
        List<StoredEvent> allEvents = eventStoreService.listAllEventsOrdered();

        Map<String, AircraftAggregateState> states = new LinkedHashMap<>();
        for (StoredEvent ev : allEvents) {
            AircraftAggregateState state = states.computeIfAbsent(
                    ev.aggregateId(),
                    AircraftAggregateState::empty
            );
            state.apply(ev.payload(), ev.version());
        }

        aircraftReadRepository.deleteAllInBatch();

        List<AircraftReadModel> rebuilt = states.values().stream()
                .filter(AircraftAggregateState::isExists)
                .map(s -> new AircraftReadModel(
                        s.getRegistrationNumber(),
                        s.getModelName(),
                        s.getStatus().name(),
                        s.getManufacturingDate(),
                        s.getSeatingCapacity(),
                        s.getModelPhotoUrl(),
                        s.getFeatures(),
                        s.getEngineType()
                ))
                .toList();

        aircraftReadRepository.saveAll(rebuilt);
        long elapsed = System.currentTimeMillis() - start;

        log.info("Read model rebuilt eventsReplayed={} aircraftsRebuilt={} durationMs={}",
                allEvents.size(), rebuilt.size(), elapsed);

        return Map.of(
                "eventsReplayed", allEvents.size(),
                "aircraftsRebuilt", rebuilt.size(),
                "durationMs", elapsed
        );
    }
}