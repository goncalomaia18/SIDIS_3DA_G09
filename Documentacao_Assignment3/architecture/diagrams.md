# Diagramas de Arquitetura — `aircraft-maintenance-service` (G09)

## 1. Vista de Contentores e Integração (C4 simplificado)

```mermaid
flowchart LR
    Client["Clientes / Gateway\n(JWT RS256)"]
    FlightOps["Flight Operations Service\n(Orquestrador Saga SFO)"]
    Airports["Airports & Routes Service\n(Passo T2 — R0 curfew)"]
    Keycloak["Keycloak IdP\n(JWKS / Roles)"]

    subgraph AMS["aircraft-maintenance-service (≥ 2 réplicas)"]
        R1["Réplica 1\n:8443 mTLS | :9081 mgmt"]
        R2["Réplica 2\n:8443 mTLS | :9081 mgmt"]
    end

    PG[("PostgreSQL 17 Partilhado\nevent_store | aircraft_snapshots\nprocessed_messages | outbox_messages\naircraft_read_model")]
    MQ[["RabbitMQ 4 (TLS 5671)\nQuorum Queues + DLQs\n(saga.t3.exchange / saga.t3.dlx)"]]

    subgraph OBS["Stack Observability (WP2)"]
        Prom["Prometheus + Alertmanager"]
        Graf["Grafana"]
        Loki["Loki ← Fluent Bit"]
        Jaeger["Jaeger v2 (OTLP 4318)"]
    end

    Client -->|HTTPS + JWT| R1 & R2
    FlightOps -->|mTLS + JWT| R1 & R2
    FlightOps <-->|AMQP TLS 5671\nsagaId + traceparent| MQ
    FlightOps -.->|HTTP/AMQP T2| Airports
    R1 & R2 -->|Valida JWT| Keycloak
    R1 & R2 <-->|Competing Consumers| MQ
    R1 & R2 <-->|OCC + Outbox SKIP LOCKED| PG
    Prom -->|scrape :9081 / :15692| R1 & R2 & MQ
    R1 & R2 -->|OTLP HTTP 4318| Jaeger
    R1 & R2 -->|JSON ECS logs| Loki
    Graf --> Prom & Loki & Jaeger

```mermaid
sequenceDiagram
    autonumber
    participant FO as Flight Ops (Orquestrador)
    participant MQ as RabbitMQ (Quorum Queues)
    participant AMS as aircraft-maintenance-service (R1/R2)
    participant DB as PostgreSQL 17

    FO->>MQ: ReserveAircraftCommand (messageId, sagaId, traceparent)
    MQ->>AMS: onReserveCommand (competing consumer)
    AMS->>DB: BEGIN REQUIRES_NEW<br/>INSERT processed_messages ON CONFLICT DO NOTHING
    DB-->>AMS: inserted = 1 (novo)
    AMS->>DB: loadCurrent (último snapshot v7*n + replay)
    AMS->>AMS: validateCanReserve (ACTIVE, sem overlap, turnaround ≥ 39 min)

    alt Válida (ex.: turnaround = 39 min)
        AMS->>DB: INSERT event_store (AircraftReserved, version+1, principal)
        Note over AMS,DB: Se (version+1) % 7 == 0 → grava aircraft_snapshots
        AMS->>DB: UPDATE processed_messages = RESERVED<br/>INSERT outbox_messages (RK: reply.reserved)
        AMS->>DB: COMMIT
    else Violação (ex.: turnaround = 38 min)
        AMS->>DB: UPDATE processed_messages = REJECTED<br/>INSERT outbox_messages (RK: reply.rejected)
        AMS->>DB: COMMIT
    else Conflito OCC (2 Sagas concorrentes)
        DB-->>AMS: UNIQUE violation → ConcurrencyConflictException
        Note over AMS: Rollback e retry (até 5x) sobre nova versão
    end

    Note over AMS,MQ: OutboxPublisherScheduler (FOR UPDATE SKIP LOCKED)<br/>extrai traceparent para manter trace único no Jaeger
    AMS->>MQ: SagaReplyMessage (messageId, aggregateVersion, processedAt)
    MQ-->>FO: aircraft.saga.replies

    rect rgb(245, 240, 255)
        Note over FO,DB: Mensagem duplicada (mesmo messageId)
        MQ->>AMS: ReserveAircraftCommand (repetido)
        AMS->>DB: INSERT processed_messages ON CONFLICT DO NOTHING → 0 linhas
        AMS-->>AMS: Devolve DUPLICATE_IGNORED (sem novo evento)
    end

    rect rgb(255, 242, 242)
        Note over FO,DB: Compensação T3 (passo posterior da Saga falhou)
        FO->>MQ: ReleaseAircraftReservationCommand (sagaId, reservationId)
        MQ->>AMS: onReleaseCommand
        AMS->>DB: INSERT event_store (ReservationReleased)<br/>INSERT outbox_messages (RK: reply.released)
        AMS->>MQ: SagaReplyMessage (RELEASED)
    end
