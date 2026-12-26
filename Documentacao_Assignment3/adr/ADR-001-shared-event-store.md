# ADR-001: Event Store partilhado em PostgreSQL 17 para múltiplas réplicas

- **Estado:** Aceite
- **Data:** 2026-12-26
- **Serviço / Grupo:** `aircraft-maintenance-service` (SIDIS_3DA_G09)
- **Requisitos relacionados:** WP1.c (Event Sourcing), WP1.a (Saga T3), WP4 (auditoria de `principal`), ISO/IEC 25010:2023 (*Reliability*, *Performance Efficiency*, *Security*)

## 1. Contexto

Na versão anterior do `aircraft-maintenance-service`, cada instância utilizava uma base de dados **H2 embebida independente** (`aircraftdb_${server.port}`) e sincronizava estado por `AircraftPeerClient` / RabbitMQ. Com os requisitos de **Event Sourcing** (WP1.c), **≥ 2 réplicas em *competing consumers*** na **Saga T3** (WP1.a), snapshots a cada **7 eventos** (`5 + (9 mod 7)`) e **auditoria por `principal`**, bases isoladas por réplica geram *split-brain*, duplicação de versões e perda de consistência nas reservas concorrentes.

## 2. Fatores de Decisão

1. **Garantia estrita de unicidade por versão (`OCC`)** quando duas réplicas processam reservas concorrentes para a mesma aeronave.
2. **Imutabilidade (*append-only*) verificável ao nível da base de dados**, impedindo `UPDATE`/`DELETE` acidentais.
3. **Transação atómica** entre *Inbox* (`processed_messages`), gravação do evento (`event_store`), snapshot (`aircraft_snapshots`) e *Outbox* (`outbox_messages`).
4. **Simplicidade operacional** para um grupo de 3 elementos (sem introduzir mais um cluster distribuído como Kafka ou EventStoreDB apenas para um serviço).
5. **Reconstrução determinística** de *read models* (`aircraft_read_model`) e consultas temporais (`?at=`).

## 3. Opções Consideradas

| Opção | Prós | Contras |
| --- | --- | --- |
| **A. Event Store por réplica + replicação via AMQP** | Sem BD central | Quebra unicidade de `version` sob concorrência, sofre *split-brain*, exige resolução manual de conflitos. |
| **B. EventStoreDB / Kafka como Event Store** | Nativo para *streams* de eventos | Overhead de operação/TLS/RBAC adicional; dificulta atomicidade ACID local com `processed_messages` e `outbox_messages` no PostgreSQL. |
| **C. PostgreSQL 17 partilhado pelas réplicas (escolhida)** | `UNIQUE (aggregate_id, version)` atómico, trigger *append-only*, `JSONB` para payload e *upcasting*, `FOR UPDATE SKIP LOCKED` no Outbox, `pg_advisory_xact_lock` no *bootstrap*. | Ponto único de falha se o PostgreSQL estiver *single-node* em dev (mitigado em produção por instância gerida/HA com réplica). |

## 4. Decisão

Adotar uma base de dados **PostgreSQL 17 partilhada** pelas réplicas do `aircraft-maintenance-service`, gerida por **Flyway** (`V1__event_store_and_saga.sql`), contendo:

- `event_store` com `CONSTRAINT uk_event_store_aggregate_version UNIQUE (aggregate_id, version)` e trigger PL/pgSQL `trg_event_store_immutable` que rejeita `UPDATE` e `DELETE`;
- `aircraft_snapshots` com snapshots periódicos a cada **7 eventos** (`SNAPSHOT_INTERVAL = 7`), reduzindo o tempo de replay sem alterar eventos históricos;
- `processed_messages` (`INSERT ... ON CONFLICT DO NOTHING`) para idempotência atómica dos consumidores AMQP;
- `outbox_messages` drenada pelas 2 réplicas com `SELECT ... FOR UPDATE SKIP LOCKED`;
- `pg_advisory_xact_lock(9021009)` no `AircraftBootstrapper` para arranque seguro simultâneo das réplicas.

Conflitos concorrentes geram `ConcurrencyConflictException` e são tratados por retry em transação `REQUIRES_NEW` (`appendWithRetry` / `AircraftSagaService`, até 5 tentativas), garantindo reavaliação da regra de negócio (disponibilidade, sobreposição e turnaround mínimo de 39 min) sobre a versão mais recente.

## 5. Consequências

- **Positivas:** zero *double booking* entre réplicas; publicação atómica de respostas da Saga T3 (Transactional Outbox); auditoria forte (`principal`, `saga_id`, `trace_id`, `occurred_at`); consultas temporais exactas via `loadAt`.
- **Negativas / Trade-offs:** acoplamento de todas as réplicas ao mesmo servidor PostgreSQL (mitigado por *readiness probe* `db`, *timeouts* e HA/backups fora de dev); o modelo de dados relacional antigo ainda convive com o Event Store até migração completa para `V2__legacy_schema.sql` (`ddl-auto=validate`).
- **Riscos e mitigação:** crescimento contínuo do `event_store` → índices em `(aggregate_id, version)` e `(aggregate_id, occurred_at)` + snapshots a cada 7 eventos; *lock contention* no bootstrap → *advisory lock* apenas durante o arranque inicial.