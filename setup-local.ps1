# Arranque de raiz num computador novo (Docker Desktop ligado). Correr na raiz do projeto.
$ErrorActionPreference = "Stop"
$dc = @("compose", "-f", "docker-compose.assignment3.yml")

foreach ($f in "docker-compose.assignment3.yml", "setup-keycloak.ps1", "monitoring/prometheus.yml", "monitoring/alerts.yml", "monitoring/grafana", "monitoring/fluent-bit/fluent-bit.conf") {
    if (-not (Test-Path $f)) { throw "Falta $f (nao foi commitado)" }
}
if (-not (Test-Path .env) -or -not (Select-String -Path .env -Pattern "^KEYCLOAK_ADMIN_PASSWORD=" -Quiet)) {
    Add-Content .env "`nKEYCLOAK_ADMIN_PASSWORD=admin" -Encoding ascii
}

& .\init-env.ps1
Write-Host "1/6 Infraestrutura"
docker @dc up -d postgres postgres-airports postgres-aircraft rabbitmq keycloak jaeger loki fluent-bit
if ($LASTEXITCODE -ne 0) { throw "O docker compose falhou" }

Write-Host "2/6 Base de dados e RabbitMQ"
docker @dc exec -T postgres sh -c 'until pg_isready -q -U flight -d flightdb; do sleep 2; done'
$db = docker @dc exec -T postgres psql -U flight -d flightdb -tAc "select 1 from pg_database where datname='flightdb_wp1'"
if ("$db".Trim() -ne "1") { docker @dc exec -T postgres createdb -U flight flightdb_wp1 }
docker @dc exec -T rabbitmq sh -c 'sleep 15; rabbitmqctl await_startup >/dev/null; rabbitmqctl add_vhost sidis-wp1 >/dev/null 2>&1; rabbitmqctl set_permissions -p sidis-wp1 sidis ''.*'' ''.*'' ''.*'''

Write-Host "3/6 Keycloak (pode demorar uns minutos)"
$kc = "http://localhost:8090"
$token = $null
for ($i = 0; $i -lt 60 -and -not $token; $i++) {
    try {
        $token = (Invoke-RestMethod -Method Post "$kc/realms/master/protocol/openid-connect/token" -Body @{
            grant_type = "password"; client_id = "admin-cli"; username = "admin"; password = "admin" }).access_token
    } catch { Start-Sleep 5 }
}
if (-not $token) { throw "O Keycloak nao respondeu" }
$h = @{ Authorization = "Bearer $token" }
if (-not (@(Invoke-RestMethod "$kc/admin/realms" -Headers $h) | ForEach-Object { $_ } | Where-Object { $_.realm -eq "sidis" })) {
    Invoke-RestMethod -Method Post "$kc/admin/realms" -Headers $h -ContentType "application/json" -Body '{"realm":"sidis","enabled":true}' | Out-Null
}
Write-Host "Nas duas perguntas seguintes escreve: admin"
& .\setup-keycloak.ps1

Write-Host "4/6 Compilar os servicos, um de cada vez (10 a 20 minutos)"
foreach ($s in "flight-blue", "flight-green", "airports-routes", "aircraft-maintenance") {
    docker @dc build $s
    if ($LASTEXITCODE -ne 0) { throw "Falhou a compilar $s" }
}

Write-Host "5/6 Arrancar tudo"
docker @dc up -d
if ($LASTEXITCODE -ne 0) { throw "O docker compose falhou" }
foreach ($port in 8080, 8083, 9081) {
    $up = $false
    for ($i = 0; $i -lt 60 -and -not $up; $i++) {
        try { $up = (Invoke-RestMethod "http://localhost:$port/actuator/health/readiness" -TimeoutSec 10).status -eq "UP" }
        catch { }
        if (-not $up) { Start-Sleep 5 }
    }
    if (-not $up) { throw "O servico da porta $port nao ficou UP" }
    Write-Host "porta $port UP"
}

Write-Host "6/6 Certificado do A320neo em LIS"
docker @dc exec -T postgres-airports psql -U airports -d airports_routes_db -c "insert into airplane_certification(aircraft_model_name,certification_number,issue_date,expiry_date,airport_pk) select 'A320neo','CERT-LIS-002',current_date-1,current_date+3650,pk from airport where iata_code='LIS' and not exists (select 1 from airplane_certification where certification_number='CERT-LIS-002')"

Write-Host "`nPRONTO. Corre o test-saga.ps1 (password admin). Grafana: http://localhost:3000" -ForegroundColor Green