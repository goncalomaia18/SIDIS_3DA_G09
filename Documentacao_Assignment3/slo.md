# SLIs e SLOs (G9)

Teste de carga k6 (load-test/slo.js) dentro do cluster: 2 minutos, 6 utilizadores virtuais em leitura nos três serviços e 1 SAGA a cada 5 s. Total: 1990 pedidos.

| Serviço | SLI | SLO | Medido (29-12-2026) |
|---|---|---|---|
| Os três | Disponibilidade (pedidos sem erro) | >= 99,5 % | 100 % |
| Flight Operations | Latência HTTP p95 | < 1 s | 55 ms |
| Airports & Routes | Latência HTTP p95 | < 500 ms | 27 ms |
| Aircraft & Maintenance | Latência HTTP p95 | < 500 ms | 14 ms |
| Flight Operations | Duração média da SAGA SFO | < 5 s | 1,41 s |

Latências e disponibilidade medidas pelo k6. Duração da SAGA obtida no Prometheus:

    sum(sidis_saga_duration_seconds_sum) / sum(sidis_saga_duration_seconds_count)