$ErrorActionPreference = "Stop"
$pass = Read-Host "Password do planner"
$login = @{ grant_type="password"; client_id="sidis-cli"; username="planner"; password=$pass }
$token = (Invoke-RestMethod -Method Post -Uri "http://localhost:8090/realms/sidis/protocol/openid-connect/token" -Body $login).access_token
$h = @{ Authorization = "Bearer $token" }
$day = (Get-Date).AddDays((Get-Random -Minimum 30 -Maximum 1000)).ToString("yyyy-MM-dd")

foreach ($time in "10:00", "11:23") {
    $body = @{ routeId="RT-OPOLIS"; registrationNumber="CS-TPA"; scheduledDateTime="${day}T${time}:00" } | ConvertTo-Json
    Invoke-RestMethod -Method Post -Uri "http://localhost:8080/api/v3/scheduled-flights" -Headers $h -ContentType "application/json" -Body $body | Format-List
    Start-Sleep -Seconds 10
}
Invoke-RestMethod -Uri "http://localhost:8080/api/scheduled-flights/aircraft/CS-TPA" -Headers $h | ConvertTo-Json -Depth 6