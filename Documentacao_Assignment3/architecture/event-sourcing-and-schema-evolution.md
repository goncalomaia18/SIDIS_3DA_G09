# Arquitetura de Event Sourcing e Evolução de Schemas (`aircraft-maintenance-service`)

## 1. Princípios e Escrita (*Append-Only*)

O estado operacional de cada aeronave (`aggregate_id` = matrícula normalizada em maiúsculas, ex.: `CS-TVA`) é derivado da sequência ordenada de eventos imutáveis gravados na tabela `event_store`:

- **Imutabilidade garantida na BD:** trigger `trg_event_store_immutable` bloqueia qualquer `UPDATE` ou `DELETE` com exceção SQL.
- **Controlo de Concorrência Otimista (OCC):** constraint `UNIQUE (aggregate_id, version)`. Escritas concorrentes sobre a mesma versão disparam `ConcurrencyConflictException`; a camada de aplicação recarrega o agregado em `REQUIRES_NEW` e revalida as invariantes (até 5 tentativas).
- **Auditoria:** todos os eventos guardam `principal NOT NULL` (proveniente de `preferred_username`/`sub` do JWT em HTTP, `actorId` em AMQP ou `system-bootstrapper` no arranque), além de `saga_id`, `trace_id` e `occurred_at` (UTC).

## 2. Catálogo dos 6 Eventos de Domínio (Schema v1)

| `event_type` | `event_version` | Campos do `payload` (`JSONB`) | Efeito no estado (`AircraftAggregateState.apply`) |
| --- | :---: | --- | --- |
| `AircraftRegistered` | 1 | `registrationNumber`, `modelName`, `manufacturingDate`, `seatingCapacity`, `modelPhotoUrl`, `features`, `engineType` | Cria o agregado (`exists = true`, `status = ACTIVE`). |
| `AircraftReserved` | 1 | `registrationNumber`, `reservationId`, `sagaId`, `flightId`, `startTime`, `endTime` | Adiciona janela em `reservations` (validada com sobreposição + turnaround ≥ **39 min**). |
| `ReservationReleased` | 1 | `registrationNumber`, `reservationId`, `sagaId`, `reason` | Remove a reserva de `reservations` (compensação da Saga T3). |
| `MaintenanceRecorded` | 1 | `registrationNumber`, `maintenanceId`, `templateName`, `description`, `componentCategory`, `startTime`, `endTime`, `expectedDurationHours`, `cost`, `status` | Regista janela em `maintenances`; manutenções não `COMPLETED` bloqueiam reservas com turnaround ≥ **39 min**. |
| `AircraftGrounded` | 1 | `registrationNumber`, `reason` | Altera `status = GROUNDED` (bloqueia novas reservas). |
| `AircraftReturnedToService` | 1 | `registrationNumber`, `notes` | Altera `status = ACTIVE`. |

## 3. Snapshots (a cada 7 eventos) e Consulta Temporal

- **Regra G09:** `SNAPSHOT_INTERVAL = 5 + (9 mod 7) = 7` eventos por aeronave.
- Sempre que `nextVersion % 7 == 0`, é persistido um registo em `aircraft_snapshots` com `snapshot_schema_version`, `state_json` e `event_occurred_at`.
- **`loadCurrent(id)`:** carrega o último snapshot e faz replay apenas de `version > snapshot.version`.
- **`loadAt(id, at)` (`GET /api/v3/aircraft/{id}/state?at=<ISO-8601>`):** seleciona o último snapshot com `event_occurred_at < at` (estritamente menor para evitar ambiguidade se 2 eventos partilharem o mesmo instante) e aplica eventos com `version > snapshot.version AND occurred_at <= at`.

## 4. Projeções CQRS e Rebuild

O serviço `ReadModelRebuilder` (`POST /api/v3/admin/projections/rebuild`, restrito a `ADMIN`) faz replay ordenado por `global_seq` de todo o `event_store`, limpa `aircraft_read_model` em batch e grava a projeção atualizada de forma transacional.

> **Nota pendente:** confirmar que `AircraftProjectionHandler` reflete continuamente todos os eventos gravados no `event_store` (ex.: `AircraftGrounded` / `AircraftReturnedToService`) e substituir os `System.out.println` legados por SLF4J.

## 5. Estratégia de Evolução de Schemas (*Upcasting*)

Como o `event_store` é estritamente imutável, **nunca** se reescrevem linhas antigas quando um contrato evolui:

1. **Mudança aditiva compatível (ex.: novo campo opcional):** incrementa-se `eventVersion()` no record Java e adiciona-se um *upcaster* em `EventSerializer.upcast(eventType, eventVersion, node)` que injeta o valor por omissão em memória durante o replay.
    - *Implementado hoje:* `MaintenanceRecorded` com `eventVersion < 1` recebe `status = "SCHEDULED"`.
    - *Exemplo futuro v1 → v2:* se `AircraftReserved` ganhar `String gate`, eventos v1 recebem `"gate": null` em memória.
2. **Mudança incompatível (*breaking change*):** cria-se um novo `eventType` ou incrementa-se `eventVersion` com tradutor explícito `v1 → v2 → ... → vN` em cadeia.
3. **Snapshots:** `aircraft_snapshots.snapshot_schema_version` permite ignorar snapshots com schema antigo (forçando replay limpo a partir do `event_store` + *upcasters*) ou migrar o `SnapshotData` na leitura.
4. **Regras de verificação:** todo novo *upcaster* deve ser acompanhado de um teste unitário em `EventSerializerTest` com o JSON histórico exato (sem alterar o JSON original).