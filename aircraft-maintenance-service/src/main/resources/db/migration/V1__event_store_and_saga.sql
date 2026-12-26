-- =========================================================
-- Event Store (append-only, versionado, com principal)
-- =========================================================
CREATE TABLE IF NOT EXISTS event_store (
                                           global_seq      BIGSERIAL       PRIMARY KEY,
                                           event_id        UUID            NOT NULL UNIQUE,
                                           aggregate_id    VARCHAR(64)     NOT NULL,
    aggregate_type  VARCHAR(64)     NOT NULL DEFAULT 'Aircraft',
    event_type      VARCHAR(100)    NOT NULL,
    event_version   INT             NOT NULL DEFAULT 1,
    version         BIGINT          NOT NULL,
    payload         JSONB           NOT NULL,
    principal       VARCHAR(255)    NOT NULL,
    saga_id         VARCHAR(128),
    trace_id        VARCHAR(64),
    occurred_at     TIMESTAMPTZ     NOT NULL,
    CONSTRAINT uk_event_store_aggregate_version UNIQUE (aggregate_id, version)
    );

CREATE INDEX IF NOT EXISTS idx_event_store_aggregate_ver
    ON event_store (aggregate_id, version);

CREATE INDEX IF NOT EXISTS idx_event_store_aggregate_time
    ON event_store (aggregate_id, occurred_at);

CREATE INDEX IF NOT EXISTS idx_event_store_saga_id
    ON event_store (saga_id);

-- Impede UPDATE e DELETE diretamente na BD (garantia append-only real)
CREATE OR REPLACE FUNCTION prevent_event_store_mutation()
RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'event_store is append-only: % operations are forbidden', TG_OP;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_event_store_immutable ON event_store;
CREATE TRIGGER trg_event_store_immutable
    BEFORE UPDATE OR DELETE ON event_store
FOR EACH ROW EXECUTE FUNCTION prevent_event_store_mutation();

-- =========================================================
-- Snapshots (a cada 7 eventos por aeronave)
-- =========================================================
CREATE TABLE IF NOT EXISTS aircraft_snapshots (
                                                  aggregate_id            VARCHAR(64) NOT NULL,
    version                 BIGINT      NOT NULL,
    snapshot_schema_version INT         NOT NULL DEFAULT 1,
    state_json              JSONB       NOT NULL,
    event_occurred_at       TIMESTAMPTZ NOT NULL,
    created_at              TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (aggregate_id, version)
    );

CREATE INDEX IF NOT EXISTS idx_snapshots_aggregate_time
    ON aircraft_snapshots (aggregate_id, event_occurred_at DESC);

-- =========================================================
-- Inbox (idempotência atómica dos consumidores AMQP)
-- =========================================================
CREATE TABLE IF NOT EXISTS processed_messages (
                                                  message_id      VARCHAR(128)    PRIMARY KEY,
    consumer_name   VARCHAR(128)    NOT NULL,
    saga_id         VARCHAR(128),
    result_status   VARCHAR(64)     NOT NULL,
    result_payload  JSONB,
    processed_at    TIMESTAMPTZ     NOT NULL
    );

-- =========================================================
-- Transactional Outbox (publicação segura para 2 réplicas)
-- =========================================================
CREATE TABLE IF NOT EXISTS outbox_messages (
                                               id              BIGSERIAL       PRIMARY KEY,
                                               message_id      VARCHAR(128)    NOT NULL UNIQUE,
    exchange_name   VARCHAR(128)    NOT NULL,
    routing_key     VARCHAR(128)    NOT NULL,
    saga_id         VARCHAR(128),
    trace_id        VARCHAR(64),
    traceparent     VARCHAR(128),
    actor_id        VARCHAR(255),
    payload         JSONB           NOT NULL,
    attempts        INT             NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ     NOT NULL,
    published_at    TIMESTAMPTZ
    );

CREATE INDEX IF NOT EXISTS idx_outbox_unpublished
    ON outbox_messages (id)
    WHERE published_at IS NULL;