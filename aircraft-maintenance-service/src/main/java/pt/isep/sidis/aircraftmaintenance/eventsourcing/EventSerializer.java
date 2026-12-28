package pt.isep.sidis.aircraftmaintenance.eventsourcing;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
public class EventSerializer {

    private final JsonMapper jsonMapper;

    public EventSerializer(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    public String serialize(AircraftDomainEvent event) {
        return jsonMapper.writeValueAsString(event);
    }

    public AircraftDomainEvent deserialize(String eventType, int eventVersion, String json) {
        JsonNode root = jsonMapper.readTree(json);
        JsonNode upcasted = upcast(eventType, eventVersion, root);
        String normalizedJson = upcasted.toString();

        return switch (eventType) {
            case "AircraftRegistered" ->
                    jsonMapper.readValue(normalizedJson, AircraftDomainEvent.AircraftRegistered.class);
            case "AircraftReserved" ->
                    jsonMapper.readValue(normalizedJson, AircraftDomainEvent.AircraftReserved.class);
            case "ReservationReleased" ->
                    jsonMapper.readValue(normalizedJson, AircraftDomainEvent.ReservationReleased.class);
            case "MaintenanceRecorded" ->
                    jsonMapper.readValue(normalizedJson, AircraftDomainEvent.MaintenanceRecorded.class);
            case "AircraftGrounded" ->
                    jsonMapper.readValue(normalizedJson, AircraftDomainEvent.AircraftGrounded.class);
            case "AircraftReturnedToService" ->
                    jsonMapper.readValue(normalizedJson, AircraftDomainEvent.AircraftReturnedToService.class);
            default -> throw new IllegalArgumentException("Unknown event type: " + eventType);
        };
    }

    /**
     * Hook de evolução de schema (upcasting).
     * Exemplo: quando AircraftReserved passar para v2 (ex.: novo campo opcional gate),
     * eventos v1 persistidos são convertidos em memória sem alterar o event_store imutável.
     */
    private JsonNode upcast(String eventType, int eventVersion, JsonNode node) {
        if (node instanceof ObjectNode obj) {
            if ("MaintenanceRecorded".equals(eventType) && eventVersion < 1) {
                if (!obj.has("status")) {
                    obj.put("status", "SCHEDULED");
                }
            }
        }
        return node;
    }

    public String serializeSnapshot(AircraftAggregateState.SnapshotData data) {
        return jsonMapper.writeValueAsString(data);
    }

    public AircraftAggregateState.SnapshotData deserializeSnapshot(String json) {
        return jsonMapper.readValue(json, AircraftAggregateState.SnapshotData.class);
    }
}