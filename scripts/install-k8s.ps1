# Instalacao de raiz no Kubernetes do Docker Desktop. Correr na raiz do projeto.
param([string]$Namespace = 'sidis-g09')
$ErrorActionPreference = 'Stop'
$dc = @('compose', '-f', 'docker-compose.assignment3.yml')
function Check([string]$What) { if ($LASTEXITCODE -ne 0) { throw "Falhou: $What" } }

foreach ($f in 'setup-keycloak.ps1', 'scripts/deploy-k8s.ps1', 'scripts/deploy-observability.ps1', 'monitoring/prometheus.yml', 'monitoring/alerts.yml', 'monitoring/grafana') {
    if (-not (Test-Path $f)) { throw "Falta $f (nao foi commitado)" }
}
if ((kubectl config current-context) -ne 'docker-desktop') { throw 'Liga o Kubernetes no Docker Desktop (contexto docker-desktop)' }
if (kubectl get namespace $Namespace --ignore-not-found -o name) { throw "O namespace $Namespace ja existe: este script e so para instalar de raiz" }
if (Test-Path .\init-env.ps1) { & .\init-env.ps1 }
if (-not (Test-Path .env) -or -not (Select-String -Path .env -Pattern '^KEYCLOAK_ADMIN_PASSWORD=' -Quiet)) {
    Add-Content .env "`nKEYCLOAK_ADMIN_PASSWORD=admin" -Encoding ascii
}

Write-Host '1/5 Compilar as imagens, uma de cada vez (10 a 20 minutos)'
foreach ($s in 'flight-blue', 'flight-green', 'airports-routes', 'aircraft-maintenance') {
    docker @dc build $s; Check "build $s"
}

Write-Host '2/5 Criar o realm do Keycloak'
docker @dc up -d --no-deps keycloak; Check 'arrancar o keycloak'
$cfg = docker @dc config --format json | Out-String | ConvertFrom-Json
$admin = [string]$cfg.services.keycloak.environment.KC_BOOTSTRAP_ADMIN_PASSWORD
$kc = 'http://localhost:8090'
$token = $null
for ($i = 0; $i -lt 60 -and -not $token; $i++) {
    try {
        $token = (Invoke-RestMethod -Method Post "$kc/realms/master/protocol/openid-connect/token" -Body @{
            grant_type = 'password'; client_id = 'admin-cli'; username = 'admin'; password = $admin }).access_token
    } catch { Start-Sleep 5 }
}
if (-not $token) { throw 'O Keycloak nao respondeu' }
$h = @{ Authorization = "Bearer $token" }
if (-not (@(Invoke-RestMethod "$kc/admin/realms" -Headers $h) | ForEach-Object { $_ } | Where-Object { $_.realm -eq 'sidis' })) {
    Invoke-RestMethod -Method Post "$kc/admin/realms" -Headers $h -ContentType 'application/json' -Body '{"realm":"sidis","enabled":true}' | Out-Null
}
Write-Host "Nas perguntas seguintes: password do admin = $admin ; password do planner = admin"
& .\setup-keycloak.ps1
docker @dc stop keycloak; Check 'parar o keycloak'
$private = Join-Path $HOME 'sidis-private'
New-Item -ItemType Directory -Force $private | Out-Null
docker @dc run --rm --no-deps -v "${private}:/export" keycloak export --realm sidis --file /export/sidis-realm.json
Check 'exportar o realm'

Write-Host '3/5 Instalar no Kubernetes'
& .\scripts\deploy-k8s.ps1 -RealmFile (Join-Path $private 'sidis-realm.json') -Namespace $Namespace -GreenReplicas 1

Write-Host '4/5 Observabilidade'
& .\scripts\deploy-observability.ps1 -Namespace $Namespace

Write-Host '5/5 Certificado de teste (A320neo em LIS)'
kubectl -n $Namespace exec deploy/postgres-airports -- psql -U airports -d airports_routes_db -c "insert into airplane_certification(aircraft_model_name,certification_number,issue_date,expiry_date,airport_pk) select 'A320neo','CERT-LIS-002',current_date-1,current_date+3650,pk from airport where iata_code='LIS' and not exists (select 1 from airplane_certification where certification_number='CERT-LIS-002')"
Check 'inserir o certificado'

Write-Host "`nPRONTO. Abre os port-forward e testa (ver as instrucoes)." -ForegroundColor Green