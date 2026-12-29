# WP2 passo 3: logs centralizados (Fluent Bit -> Loki -> Grafana). Correr na raiz do projeto.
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

Save "monitoring/fluent-bit/fluent-bit.conf" @'
[SERVICE]
    Flush        1
    Log_Level    info

[INPUT]
    Name         forward
    Listen       0.0.0.0
    Port         24224

[OUTPUT]
    Name             loki
    Match            sidis.*
    Host             loki
    Port             3100
    Labels           job=sidis, service=$TAG[1]
    Remove_Keys      container_id, container_name, source
    Drop_Single_Key  raw
'@

Save "monitoring/grafana/provisioning/datasources/loki.yml" @'
apiVersion: 1
datasources:
  - name: Loki
    uid: loki
    type: loki
    access: proxy
    url: http://loki:3100
'@

Save "monitoring/grafana/dashboards/logs.json" @'
{
  "uid": "sidis-logs",
  "title": "Logs centralizados",
  "schemaVersion": 39,
  "refresh": "10s",
  "time": { "from": "now-30m", "to": "now" },
  "templating": { "list": [
    { "name": "service", "label": "Servico", "type": "custom",
      "query": "flight-blue,flight-green,airports-routes,aircraft-maintenance",
      "includeAll": true, "allValue": ".+", "multi": true,
      "current": { "text": "All", "value": "$__all" } },
    { "name": "search", "label": "Procurar (sagaId, traceId, ERROR)", "type": "textbox",
      "query": "", "current": { "text": "", "value": "" } }
  ] },
  "panels": [
    { "id": 1, "title": "Linhas de log por servico", "type": "timeseries",
      "datasource": { "type": "loki", "uid": "loki" },
      "gridPos": { "x": 0, "y": 0, "w": 24, "h": 7 },
      "targets": [ { "refId": "A", "legendFormat": "{{service}}",
        "expr": "sum by (service) (count_over_time({job=\"sidis\", service=~\"${service:regex}\"} |= \"$search\" [1m]))" } ] },
    { "id": 2, "title": "Logs", "type": "logs",
      "datasource": { "type": "loki", "uid": "loki" },
      "gridPos": { "x": 0, "y": 7, "w": 24, "h": 20 },
      "options": { "showTime": true, "wrapLogMessage": true, "enableLogDetails": true, "sortOrder": "Descending" },
      "targets": [ { "refId": "A",
        "expr": "{job=\"sidis\", service=~\"${service:regex}\"} |= \"$search\"" } ] }
  ]
}
'@

# --- Compose ---
$c = [IO.File]::ReadAllText($compose)
$nl = "`n"
if ($c.Contains("`r`n")) { $nl = "`r`n" }

foreach ($s in "flight-blue", "flight-green", "airports-routes", "aircraft-maintenance") {
    if ($c.Contains("tag: sidis.$s")) { continue }
    $re = [regex]("(?m)^  " + $s + ":[ \t]*\r?\n")
    if (-not $re.IsMatch($c)) { throw "Nao encontrei o servico $s no compose" }
    $block = @(
        "  ${s}:",
        "    logging:",
        "      driver: fluentd",
        "      options:",
        "        fluentd-address: 127.0.0.1:24224",
        "        fluentd-async: `"true`"",
        "        tag: sidis.$s"
    ) -join $nl
    $c = $re.Replace($c, { param($m) $block + $nl }, 1)
}

if ($c -notmatch '(?m)^  loki:') {
    $extra = @'
  loki:
    image: grafana/loki:3.5.0
    ports:
      - "127.0.0.1:3100:3100"

  fluent-bit:
    image: fluent/fluent-bit:4.0.3
    command: ["/fluent-bit/bin/fluent-bit", "-c", "/fluent-bit/etc/fluent-bit.conf"]
    ports:
      - "127.0.0.1:24224:24224"
    volumes:
      - ./monitoring/fluent-bit/fluent-bit.conf:/fluent-bit/etc/fluent-bit.conf:ro
    depends_on:
      - loki


'@
    $re = [regex]'(?m)^volumes:'
    if (-not $re.IsMatch($c)) { throw "Nao encontrei a seccao volumes: no compose" }
    $c = $re.Replace($c, { param($m) $extra + $m.Value }, 1)
}
[IO.File]::WriteAllText($compose, $c)
Write-Host "OK docker-compose.assignment3.yml"

docker compose -f docker-compose.assignment3.yml up -d --no-deps loki fluent-bit
if ($LASTEXITCODE -ne 0) { throw "O docker compose falhou, ve o erro acima" }
docker compose -f docker-compose.assignment3.yml up -d --no-deps --force-recreate grafana flight-blue flight-green airports-routes aircraft-maintenance
if ($LASTEXITCODE -ne 0) { throw "O docker compose falhou, ve o erro acima" }
Write-Host "`nPRONTO. Espera 1 minuto e abre http://localhost:3000 -> Dashboards -> SIDIS -> Logs centralizados" -ForegroundColor Green