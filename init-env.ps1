# Cria no .env (fora do Git) as passwords que faltam. Valores aleatorios em instalacoes novas.
function Set-Missing($name, $value) {
    if (-not (Test-Path .env) -or -not (Select-String -Path .env -Pattern "^$name=" -Quiet)) {
        Add-Content .env "`n$name=$value" -Encoding ascii
    }
}
foreach ($n in "FLIGHT_DB_PASSWORD", "AIRPORTS_DB_PASSWORD", "AIRCRAFT_DB_PASSWORD", "RABBITMQ_PASSWORD", "GRAFANA_ADMIN_PASSWORD") {
    Set-Missing $n ([guid]::NewGuid().ToString("N"))
}
Set-Missing "KEYCLOAK_ADMIN_PASSWORD" "admin"