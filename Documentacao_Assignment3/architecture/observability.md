# Observability — `aircraft-maintenance-service` (WP2)

## 1. Visão Geral (3 Pilares)

| Pilar | Tecnologia (Docker Compose) | Endpoint / Porta | Finalidade |
| --- | --- | --- | --- |
| **Logs** | Spring Boot 4 ECS JSON → Fluent Bit `5.2.2` → Loki `3.6.24` | `24224` / `3100` | Logs estruturados em JSON com `traceId`, `sagaId`, `mtlsClient` (sem `System.out.println` no fluxo principal). |
| **Métricas** | Micrometer + Actuator → Prometheus `v3.14.0` → Grafana `12.3.11` | `9081` (`/actuator/prometheus`) / `9090` / `3000` | RED (rate, error rate, p50/p95/p99), métricas próprias da Saga T3 e profundidade de filas RabbitMQ. |
| **Traces** | OpenTelemetry → Jaeger v2 `2.23.0` | `4318/v1/traces` (OTLP HTTP) / `16686` (UI) | Trace distribuído único de ponta a ponta (HTTP → AMQP → Outbox `@Scheduled`). |

## 2. Propagação de `traceId` e `sagaId`

- **HTTP (`RequestLoggingFilter`):** resolve `X-Saga-Id` (ou query param `sagaId`), coloca no `MDC`, adiciona a tag `saga.id` ao span OpenTelemetry ativo e devolve `X-Saga-Id` / `X-Trace-Id` na resposta.
- **AMQP consumidor (`AircraftSagaConsumer`):** extrai `sagaId`, `traceId`, `traceparent` e `actorId` dos headers AMQP (nunca transporta tokens JWT crus).
- **AMQP produtor (`OutboxPublisherScheduler`):** como `@Scheduled` corre fora do pedido original, utiliza `Propagator.extract(...)` sobre o `traceparent` gravado na tabela `outbox_messages`, garantindo que a publicação da resposta/compensação aparece **no mesmo trace do Jaeger**.

## 3. Métricas Expostas e Queries PromQL

| Métrica / Painel | PromQL |
| --- | --- |
| **Request rate (req/s)** | `sum by (replica) (rate(http_server_requests_seconds_count{job="aircraft-maintenance-service"}[1m]))` |
| **Error rate 5xx (%)** | `sum(rate(http_server_requests_seconds_count{job="aircraft-maintenance-service",status=~"5.."}[5m])) / clamp_min(sum(rate(http_server_requests_seconds_count{job="aircraft-maintenance-service"}[5m])), 0.001)` |
| **Latências p50 / p95 / p99** | `histogram_quantile(0.95, sum by (le) (rate(http_server_requests_seconds_bucket{job="aircraft-maintenance-service"}[5m])))` (trocar `0.95` por `0.50` / `0.99`) |
| **Saga T3 por resultado** | `sum by (command, outcome, reason) (rate(saga_t3_commands_total[5m]))` |
| **Profundidade de filas / DLQ** | `rabbitmq_queue_messages_ready{queue=~"aircraft\\.saga\\..*"}` *(requer `rabbitmq_prometheus` na porta `15692`)* |

**Query LogQL (Loki):**
```logql
{service_name="aircraft-maintenance-service"} |= "<SAGA_ID_OU_TRACE_ID>"