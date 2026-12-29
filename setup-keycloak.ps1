$ErrorActionPreference = "Stop"
$kc = "http://localhost:8090"
$admin = "$kc/admin/realms/sidis"

function NewSecret { [guid]::NewGuid().ToString("N") }
function EnvValue($name) {
    $v = [Environment]::GetEnvironmentVariable($name)
    if (-not $v -and (Test-Path .env)) {
        $line = Get-Content .env | Where-Object { $_ -like "$name=*" } | Select-Object -First 1
        if ($line) { $v = $line.Substring($name.Length + 1) }
    }
    if (-not $v) { $v = NewSecret; Add-Content .env "`n$name=$v" -Encoding ascii }
    return $v
}
$flightSecret   = EnvValue "FLIGHT_OAUTH_CLIENT_SECRET"
$aircraftSecret = EnvValue "FLIGHT_AIRCRAFT_OAUTH_CLIENT_SECRET"
$promFile = "monitoring/secrets/prometheus-client-secret"
if (-not (Test-Path $promFile)) {
    New-Item -ItemType Directory -Force "monitoring/secrets" | Out-Null
    Set-Content $promFile (NewSecret) -NoNewline -Encoding ascii
}
$promSecret = (Get-Content $promFile -Raw).Trim()
foreach ($e in ".env", "monitoring/secrets/") {
    if (-not (Test-Path .gitignore) -or -not (Select-String -Path .gitignore -SimpleMatch $e -Quiet)) {
        Add-Content .gitignore "`n$e" -Encoding ascii
    }
}

$adminPass = Read-Host "Password do admin do Keycloak"
$login = @{ grant_type="password"; client_id="admin-cli"; username="admin"; password=$adminPass }
$token = (Invoke-RestMethod -Method Post -Uri "$kc/realms/master/protocol/openid-connect/token" -Body $login).access_token
$h = @{ Authorization = "Bearer $token" }

function Api($method, $path, $body) {
    $p = @{ Method=$method; Uri="$admin$path"; Headers=$h }
    if ($null -ne $body) { $p.Body = ConvertTo-Json -InputObject $body -Depth 6; $p.ContentType = "application/json" }
    Invoke-RestMethod @p
}
function PostIfNew($path, $body) {
    try { Api Post $path $body | Out-Null }
    catch { if ([int]$_.Exception.Response.StatusCode -ne 409) { throw } }
}
function GiveRole($userId, $roleName) {
    $role = Api Get "/roles/$roleName"
    Api Post "/users/$userId/role-mappings/realm" @($role) | Out-Null
}
function EnsureClient($clientId, $secret, $audiences, $serviceRole) {
    $public = -not $secret
    $def = @{ clientId=$clientId; enabled=$true; publicClient=$public; standardFlowEnabled=$false
              directAccessGrantsEnabled=$public; serviceAccountsEnabled=(-not $public) }
    if ($secret) { $def.secret = $secret }
    $found = Api Get "/clients?clientId=$clientId"
    if (-not $found.id) { Api Post "/clients" $def | Out-Null; $found = Api Get "/clients?clientId=$clientId" }
    else { Api Put "/clients/$($found.id)" $def | Out-Null }
    $id = $found.id
    foreach ($aud in $audiences) {
        PostIfNew "/clients/$id/protocol-mappers/models" @{
            name="aud-$aud"; protocol="openid-connect"; protocolMapper="oidc-audience-mapper"
            config=@{ "included.custom.audience"=$aud; "access.token.claim"="true"; "id.token.claim"="false" } }
    }
    if ($serviceRole) { GiveRole (Api Get "/clients/$id/service-account-user").id $serviceRole }
    Write-Host "client OK: $clientId"
}

foreach ($r in "FLIGHT_PLANNER", "SERVICE_FLIGHT_OPERATIONS", "MONITORING") { PostIfNew "/roles" @{ name=$r } }
EnsureClient "sidis-cli" $null @("flight-operations-service","airports-routes-api","aircraft-maintenance-api") $null
EnsureClient "flight-operations-service" $flightSecret @("flight-operations-service") "SERVICE_FLIGHT_OPERATIONS"
EnsureClient "sidis-flight-aircraft" $aircraftSecret @("aircraft-maintenance-api") "FLIGHT_PLANNER"
EnsureClient "sidis-prometheus" $promSecret @("flight-operations-service","airports-routes-api") "MONITORING"

$user = Api Get "/users?username=planner&exact=true"
if (-not $user.id) { Api Post "/users" @{ username="planner"; enabled=$true } | Out-Null; $user = Api Get "/users?username=planner&exact=true" }
$pass = Read-Host "Password nova para o utilizador planner"
Api Put "/users/$($user.id)" @{ enabled=$true; emailVerified=$true; email="planner@sidis.local"
    firstName="Flight"; lastName="Planner"; requiredActions=@() } | Out-Null
Api Put "/users/$($user.id)/reset-password" @{ type="password"; value=$pass; temporary=$false } | Out-Null
GiveRole $user.id "FLIGHT_PLANNER"
Write-Host "PRONTO"
