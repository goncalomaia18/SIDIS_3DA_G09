package pt.isep.sidis.flightoperations.saga;

public enum SagaStatus {
    STARTED,
    WAITING_T2,
    WAITING_T3,
    COMPLETED,
    COMPENSATING_T2,
    COMPENSATING_T1,
    COMPENSATED,
    FAILED
}