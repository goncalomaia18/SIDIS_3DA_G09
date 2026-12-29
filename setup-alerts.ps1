# WP2 passo 4: os tres alertas obrigatorios no Prometheus. Correr na raiz do projeto.
$ErrorActionPreference = "Stop"
$root = (Get-Location).Path
$compose = Join-Path $root "docker-compose.assignment3.yml"
$prom = Join-Path $root "monitoring/prometheus.yml"
if (-not (Test-Path $compose)) { throw "Corre isto na pasta onde esta o docker-compose.assignment3.yml" }

[IO.File]::WriteAllText((Join-Path $root "monitoring/alerts.yml"), @'
groups:
  - name: sidis-wp2
    rules:
      - alert: TaxaCompensacaoSagaAlta
        expr: sum(increase(sidis_saga_compensated_total[5m])) / clamp_min(sum(increase(sidis_saga_started_total[5m])), 1) > 0.05
        labels:
          severity: warning
        annotations:
          summary: "Mais de 5% das SAGAs foram compensadas nos ultimos 5 minutos"

      - alert: CircuitBreakerAberto
        expr: max by (job, instance, name) (resilience4j_circuitbreaker_state{state=~"open|forced_open"}) == 1
        for: 1m
        labels:
          severity: critical
        annotations:
          summary: "Circuit breaker {{ $labels.name }} aberto ha mais de 1 minuto"

      - alert: LatenciaP95Alta
        expr: histogram_quantile(0.95, sum by (le, job) (rate(http_server_requests_seconds_bucket{uri!~"/actuator.*"}[5m]))) > 0.5
        for: 1m
        labels:
          severity: warning
        annotations:
          summary: "p95 acima de 500 ms em {{ $labels.job }}"
'@)
Write-Host "OK monitoring/alerts.yml"

$p = [IO.File]::ReadAllText($prom)
if (-not $p.Contains("rule_files")) {
    [IO.File]::WriteAllText($prom, "rule_files:`n  - /etc/prometheus/alerts.yml`n`n" + $p)
}
Write-Host "OK monitoring/prometheus.yml"

$c = [IO.File]::ReadAllText($compose)
if (-not $c.Contains("/etc/prometheus/alerts.yml")) {
    $re = [regex]'(?m)^([ \t]*)- \./monitoring/prometheus\.yml:/etc/prometheus/prometheus\.yml:ro[ \t]*(\r?\n)'
    if (-not $re.IsMatch($c)) { throw "Nao encontrei o volume do prometheus.yml no compose" }
    $c = $re.Replace($c, { param($m) $m.Value + $m.Groups[1].Value + "- ./monitoring/alerts.yml:/etc/prometheus/alerts.yml:ro" + $m.Groups[2].Value }, 1)
    [IO.File]::WriteAllText($compose, $c)
}
Write-Host "OK docker-compose.assignment3.yml"

docker compose -f docker-compose.assignment3.yml up -d --no-deps --force-recreate prometheus
if ($LASTEXITCODE -ne 0) { throw "O docker compose falhou, ve o erro acima" }
Write-Host "`nPRONTO. Abre http://localhost:9090/alerts" -ForegroundColor Green