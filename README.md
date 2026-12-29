# AISafe Flight Management System — SIDIS Assignment 3 (Grupo G09)

Três microsserviços (Flight Operations, Airports & Routes, Aircraft & Maintenance) com SAGA orquestrada,
Event Sourcing, observabilidade, resiliência, segurança JWT/OAuth2 e deployment Blue-Green em Kubernetes.

Variantes G09: R0 (night curfew), A1 (designador de voo), F4 (respostas duplicadas/fora de ordem),
D1 (Blue-Green), Q1. Turnaround 39 min, snapshot a cada 7 eventos.

## Pré-requisitos
- Windows com Docker Desktop, **Kubernetes ligado** (contexto `docker-desktop`), pelo menos 8 GB para o Docker.
- PowerShell 5.1 ou superior. Node.js (só para correr as coleções Postman com Newman).

## Instalação de raiz no Kubernetes
Na raiz do projeto, com o namespace `sidis-g09` ainda inexistente:

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\install-k8s.ps1
```

O script compila as imagens (10 a 20 minutos), cria o realm do Keycloak, instala bases de dados, RabbitMQ,
Keycloak, Jaeger, os três serviços, Prometheus, Grafana, Loki e Fluent Bit, e insere os dados de teste.
Quando pedir, a password do admin é a indicada pelo script e a do planner é `admin` (só para demonstração).
As restantes passwords são geradas no ficheiro `.env`, que não vai para o Git.

Confirmar:

```powershell
kubectl -n sidis-g09 get pods
```

## Aceder ao sistema
Cada linha fica num terminal próprio:

```powershell
kubectl -n sidis-g09 port-forward svc/keycloak 8090:8080
kubectl -n sidis-g09 port-forward svc/flight-operations 8080:8080
kubectl -n sidis-g09 port-forward svc/aircraft-maintenance 8081:8081
kubectl -n sidis-g09 port-forward svc/airports-routes 8083:8083
kubectl -n sidis-g09 port-forward svc/grafana 3000:3000
kubectl -n sidis-g09 port-forward svc/prometheus 9090:9090
kubectl -n sidis-g09 port-forward svc/jaeger 16686:16686
```

A password do Grafana (utilizador `admin`) é `GRAFANA_ADMIN_PASSWORD` no `.env`.

## Testes
| O quê | Comando |
|---|---|
| SAGA: sucesso, compensação (turnaround), curfew R0, v2 | `npx newman run postman/sidis-sfo-saga.postman_collection.json` |
| Segurança JWT (válido, ausente, expirado, issuer, audience, roles) | `npx newman run postman/sidis-wp4-seguranca.postman_collection.json --env-var adminPassword=<admin> --env-var plannerPassword=admin` |
| Unitários e contratos Pact | `mvnw test` (ou `mvn verify`) em cada serviço |
| Carga e SLOs (k6, dentro do cluster) | ver abaixo |

```powershell
function Token($u) {(irm -Method Post "http://localhost:8090/realms/sidis/protocol/openid-connect/token" -Body @{grant_type="password";client_id="sidis-cli";username=$u;password="admin"}).access_token}
Get-Content -Raw load-test/slo.js | kubectl -n sidis-g09 run k6 -i --rm --restart=Never --pod-running-timeout=5m --image=grafana/k6 --env="TOKEN=$(Token planner)" -- run -
```

## Blue-Green e rollback
```powershell
kubectl -n sidis-g09 set selector service/flight-operations app=flight-green
kubectl -n sidis-g09 get svc flight-operations -o jsonpath='{.spec.selector.app}'
kubectl -n sidis-g09 set selector service/flight-operations app=flight-blue   # rollback
```
Depois de trocar a cor, reabrir o port-forward do `flight-operations`.

## Ambiente local com Docker Compose (desenvolvimento)
```powershell
.\setup-local.ps1
```

## CI/CD
`.github/workflows/ci.yml`: build e testes, publicação das imagens no GHCR, Postman (Newman) e instalação
de raiz num cluster kind.

## Documentação
- APIs: `openapi.yaml` e `catalog-info.yaml` na pasta de cada serviço.
- Arquitetura, ADR e SLOs: `Documentacao_Assignment3/`.
- Contratos: `contracts/`.

## Limitações conhecidas
O tráfego interno no cluster não usa mTLS nem TLS no RabbitMQ; os perfis e `scripts/generate-certs.sh`
existem mas não estão ativos. As passwords de demonstração não são para produção.
