# WP2 passo 2: Prometheus + Grafana para os tres servicos. Correr na raiz do projeto.
$ErrorActionPreference = "Stop"
$root = (Get-Location).Path
$compose = Join-Path $root "docker-compose.assignment3.yml"
if (-not (Test-Path $compose)) { throw "Corre isto na pasta onde esta o docker-compose.assignment3.yml" }

function Save($path, $text) {
    $full = Join-Path $root $path
    New-Item -ItemType Directory -Force (Split-Path $full) | Out-Null
    [IO.File]::WriteAllText($full, $text)
    Write-Host "OK $path"
}

Save "monitoring/prometheus.yml" @'
global:
  scrape_interval: 15s

scrape_configs:
  - job_name: "flight-operations"
    metrics_path: "/actuator/prometheus"
    oauth2:
      client_id: "sidis-prometheus"
      client_secret_file: "/run/secrets/prometheus_client_secret"
      token_url: "http://keycloak:8080/realms/sidis/protocol/openid-connect/token"
    static_configs:
      - targets: ["flight-blue:8080", "flight-green:8080"]

  - job_name: "airports-routes"
    metrics_path: "/actuator/prometheus"
    static_configs:
      - targets: ["airports-routes:8083"]

  - job_name: "aircraft-maintenance"
    metrics_path: "/actuator/prometheus"
    static_configs:
      - targets: ["aircraft-maintenance:9081"]

  - job_name: "rabbitmq"
    metrics_path: "/metrics/detailed"
    params:
      family: ["queue_coarse_metrics"]
    static_configs:
      - targets: ["rabbitmq:15692"]
'@

Save "monitoring/grafana/provisioning/datasources/prometheus.yml" @'
apiVersion: 1
datasources:
  - name: Prometheus
    uid: prometheus
    type: prometheus
    access: proxy
    url: http://prometheus:9090
    isDefault: true
'@

Save "monitoring/grafana/provisioning/dashboards/sidis.yml" @'
apiVersion: 1
providers:
  - name: sidis
    folder: SIDIS
    type: file
    options:
      path: /var/lib/grafana/dashboards
'@

# --- Dashboards: um por servico ---
function Panel($id, $title, $x, $y, $w, $type, $unit, $queries) {
    $targets = @()
    $i = 0
    foreach ($q in $queries) {
        $targets += @{ refId = [string][char](65 + $i); expr = $q[0]; legendFormat = $q[1] }
        $i++
    }
    return @{
        id = $id; title = $title; type = $type
        datasource = @{ type = "prometheus"; uid = "prometheus" }
        gridPos = @{ x = $x; y = $y; w = $w; h = 8 }
        fieldConfig = @{ defaults = @{ unit = $unit }; overrides = @() }
        targets = $targets
    }
}

function Dashboard($job, $title, $queuePattern, $extra) {
    $http = "http_server_requests_seconds"
    $sel = "job=`"$job`",uri!~`"/actuator.*`""
    $panels = @(
        (Panel 1 "Instancias UP" 0 0 6 "stat" "none" @(,@("sum(up{job=`"$job`"})", "up"))),
        (Panel 2 "Pedidos HTTP por segundo" 6 0 9 "timeseries" "reqps" @(,@("sum by (method, uri, status) (rate(${http}_count{$sel}[5m]))", "{{method}} {{uri}} {{status}}"))),
        (Panel 3 "Erros 5xx por segundo" 15 0 9 "timeseries" "reqps" @(,@("sum(rate(${http}_count{$sel,status=~`"5..`"}[5m])) or vector(0)", "5xx"))),
        (Panel 4 "Latencia HTTP p50 / p95 / p99" 0 8 12 "timeseries" "s" @(
            @("histogram_quantile(0.50, sum by (le) (rate(${http}_bucket{$sel}[5m])))", "p50"),
            @("histogram_quantile(0.95, sum by (le) (rate(${http}_bucket{$sel}[5m])))", "p95"),
            @("histogram_quantile(0.99, sum by (le) (rate(${http}_bucket{$sel}[5m])))", "p99"))),
        (Panel 5 "Profundidade das filas RabbitMQ" 12 8 12 "timeseries" "short" @(,@("sum by (queue) (rabbitmq_detailed_queue_messages{queue=~`"$queuePattern`"})", "{{queue}}"))),
        (Panel 6 "Memoria heap" 0 16 12 "timeseries" "bytes" @(,@("sum by (instance) (jvm_memory_used_bytes{job=`"$job`",area=`"heap`"})", "{{instance}}"))),
        (Panel 7 "CPU do processo" 12 16 12 "timeseries" "percentunit" @(,@("process_cpu_usage{job=`"$job`"}", "{{instance}}")))
    ) + $extra
    $d = @{ uid = "sidis-$job"; title = $title; schemaVersion = 39; refresh = "10s"
            time = @{ from = "now-30m"; to = "now" }; panels = $panels }
    Save "monitoring/grafana/dashboards/$job.json" ($d | ConvertTo-Json -Depth 12)
}

$saga = @(
    (Panel 8 "SAGA: total iniciadas / concluidas / compensadas" 0 24 12 "stat" "none" @(
        @("sum(sidis_saga_started_total)", "iniciadas"),
        @("sum(sidis_saga_completed_total)", "concluidas"),
        @("sum(sidis_saga_compensated_total)", "compensadas"))),
    (Panel 9 "SAGA: taxa de compensacao (5 min)" 12 24 12 "timeseries" "percentunit" @(,@("sum(increase(sidis_saga_compensated_total[5m])) / clamp_min(sum(increase(sidis_saga_started_total[5m])), 1)", "compensacao")))
)
$t3 = @(
    (Panel 8 "SAGA T3: comandos por resultado" 0 24 24 "timeseries" "short" @(,@("sum by (command, outcome, reason) (saga_t3_commands_total)", "{{command}} {{outcome}} {{reason}}")))
)

Dashboard "flight-operations" "Flight Operations" "saga\\.responses|aircraft\\.saga\\.replies" $saga
Dashboard "airports-routes" "Airports and Routes" "airports.*" @()
Dashboard "aircraft-maintenance" "Aircraft Maintenance" "aircraft.*" $t3

# --- Compose ---
$c = [IO.File]::ReadAllText($compose)

# histogramas HTTP no Airports (necessario para p50/p95/p99)
if ($c -notmatch 'percentiles-histogram') {
    $old = '{"spring.security.oauth2.resourceserver.jwt.audiences":["airports-routes-api"]}'
    $new = '{"management.metrics.distribution.percentiles-histogram.http.server.requests":true,"spring.security.oauth2.resourceserver.jwt.audiences":["airports-routes-api"]}'
    if (-not $c.Contains($old)) { throw "Nao encontrei o SPRING_APPLICATION_JSON do airports-routes" }
    $c = $c.Replace($old, $new)
}

if ($c -notmatch '(?m)^  grafana:') {
    $grafana = @'
  grafana:
    image: grafana/grafana:12.4.0
    ports:
      - "127.0.0.1:3000:3000"
    environment:
      GF_SECURITY_ADMIN_PASSWORD: ${GRAFANA_ADMIN_PASSWORD:-admin}
    volumes:
      - ./monitoring/grafana/provisioning:/etc/grafana/provisioning:ro
      - ./monitoring/grafana/dashboards:/var/lib/grafana/dashboards:ro
    depends_on:
      - prometheus


'@
    $re = [regex]'(?m)^volumes:'
    if (-not $re.IsMatch($c)) { throw "Nao encontrei a seccao volumes: no compose" }
    $c = $re.Replace($c, { param($m) $grafana + $m.Value }, 1)
}
[IO.File]::WriteAllText($compose, $c)
Write-Host "OK docker-compose.assignment3.yml"

docker compose -f docker-compose.assignment3.yml up -d --no-deps --force-recreate airports-routes prometheus grafana
if ($LASTEXITCODE -ne 0) { throw "O docker compose falhou, ve o erro acima" }
Write-Host "`nPRONTO. Grafana em http://localhost:3000 (admin / admin)" -ForegroundColor Green