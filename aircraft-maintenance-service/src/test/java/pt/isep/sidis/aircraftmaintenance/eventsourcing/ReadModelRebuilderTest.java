package pt.isep.sidis.aircraftmaintenance.eventsourcing;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import pt.isep.sidis.aircraftmaintenance.readmodel.AircraftReadModel;
import pt.isep.sidis.aircraftmaintenance.repositories.AircraftReadRepository;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReadModelRebuilderTest {

    @Test
    void rebuildsAircraftReadModelWithLatestProjectedStatus() {
        AircraftEventStoreService store = mock(AircraftEventStoreService.class);
        AircraftReadRepository repo = mock(AircraftReadRepository.class);

        when(store.listAllEventsOrdered()).thenReturn(List.of(
                new StoredEvent(1L, UUID.randomUUID(), "CS-TVA", "AircraftRegistered", 1, 1L,
                        new AircraftDomainEvent.AircraftRegistered(
                                "CS-TVA", "A320neo", LocalDate.of(2022, 1, 10), 180,
                                "url", "feat", "PW1100G"),
                        "system-bootstrapper", null, "t1", Instant.parse("2026-12-28T09:00:00Z")),
                new StoredEvent(2L, UUID.randomUUID(), "CS-TVA", "AircraftGrounded", 1, 2L,
                        new AircraftDomainEvent.AircraftGrounded("CS-TVA", "ENGINE_CHECK"),
                        "engineer-1", null, "t2", Instant.parse("2026-12-28T10:00:00Z"))
        ));

        ReadModelRebuilder rebuilder = new ReadModelRebuilder(store, repo);
        Map<String, Object> result = rebuilder.rebuildAircraftReadModel();

        assertEquals(2, result.get("eventsReplayed"));
        assertEquals(1, result.get("aircraftsRebuilt"));
        verify(repo).deleteAllInBatch();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<AircraftReadModel>> captor = ArgumentCaptor.forClass(List.class);
        verify(repo).saveAll(captor.capture());

        List<AircraftReadModel> saved = captor.getValue();
        assertEquals(1, saved.size());
        assertEquals("CS-TVA", saved.get(0).getRegistrationNumber());
        assertEquals("GROUNDED", saved.get(0).getStatus());
    }
}
