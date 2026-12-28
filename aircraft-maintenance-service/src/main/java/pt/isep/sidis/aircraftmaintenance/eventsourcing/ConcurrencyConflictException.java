package pt.isep.sidis.aircraftmaintenance.eventsourcing;

public class ConcurrencyConflictException extends RuntimeException {
    private final String aggregateId;
    private final long expectedVersion;

    public ConcurrencyConflictException(String aggregateId, long expectedVersion, String message) {
        super(message);
        this.aggregateId = aggregateId;
        this.expectedVersion = expectedVersion;
    }

    public String getAggregateId() {
        return aggregateId;
    }

    public long getExpectedVersion() {
        return expectedVersion;
    }
}