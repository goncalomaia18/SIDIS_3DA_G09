# SIDIS Assignment 3 - local Kubernetes deployment (Docker Desktop).
# Run from the repository root. Uses the resolved Compose config, never writes
# resolved credentials to disk. The private Keycloak export is NOT a Git file.
[CmdletBinding()]
param(
    [ValidateSet('Infrastructure','Applications','Monitoring','All')][string]$Phase = 'All',
    [string]$ComposeFile = 'docker-compose.assignment3.yml',
    [string]$RealmFile = '',
    [ValidateRange(1,2)][int]$GreenReplicas = 2,
    [string]$Namespace = 'sidis'
)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$OutputEncoding = New-Object System.Text.UTF8Encoding($false)
if (-not (Test-Path -LiteralPath $ComposeFile -PathType Leaf)) { throw 'Run this script from the repository root.' }
$context = (kubectl config current-context | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $context -ne 'docker-desktop') { throw 'This script is for the local docker-desktop Kubernetes context only.' }
$cfgText = docker compose -f $ComposeFile config --format json
if ($LASTEXITCODE -ne 0) { throw 'Cannot resolve Docker Compose configuration.' }
$cfg = $cfgText | Out-String | ConvertFrom-Json
# A private exported realm is the authoritative source of confidential client
# credentials for a clean installation. Never print or commit it.
$realm = $null
if ($RealmFile) {
    if (-not (Test-Path -LiteralPath $RealmFile -PathType Leaf)) { throw 'Private realm file does not exist.' }
    $realm = Get-Content -LiteralPath $RealmFile -Raw | ConvertFrom-Json
    if ($realm.realm -ne 'sidis') { throw 'Expected the realm named sidis.' }
}
function Get-RealmClientSecret([string]$ClientId) {
    if ($null -eq $realm) { return $null }
    $client = @($realm.clients | Where-Object { $_.clientId -eq $ClientId })
    if ($client.Count -ne 1 -or -not $client[0].secret -or $client[0].secret -match '^\*+$') { return $null }
    return [string]$client[0].secret
}
function Add-TextSecret([string]$Name,[string]$Key,[string]$Value) {
    $data = @{}; $data[$Key] = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($Value))
    Apply-Object @{apiVersion='v1';kind='Secret';metadata=@{name=$Name;namespace=$Namespace};type='Opaque';data=$data}
}

function Apply-Object($Object) {
    $json = ConvertTo-Json -InputObject $Object -Depth 100 -Compress
    $json | kubectl --context $context --request-timeout=90s apply --server-side --field-manager=sidis-deploy -f -
    if ($LASTEXITCODE -ne 0) { throw ('kubectl apply failed for ' + $Object.kind + '/' + $Object.metadata.name) }
}
function New-ObjectManifest([string]$Api, [string]$Kind, [string]$Name, $Spec) {
    return @{ apiVersion=$Api; kind=$Kind; metadata=@{ name=$Name; namespace=$Namespace }; spec=$Spec }
}
function Get-ServiceConfig([string]$Name) {
    $entry = $cfg.services.PSObject.Properties[$Name]
    if ($null -eq $entry) { throw "Missing Compose service: $Name" }
    return $entry.Value
}
function Get-Environment([string]$Name) {
    $svc = Get-ServiceConfig $Name
    $result = @{}
    if ($null -ne $svc.environment) {
        foreach ($p in $svc.environment.PSObject.Properties) {
            if ($null -ne $p.Value) { $result[$p.Name] = [string]$p.Value }
        }
    }
    return $result
}
function Get-Image([string]$Name) {
    $svc = Get-ServiceConfig $Name
    if ($svc.image) { return [string]$svc.image }
    # Compose auto-generated local images are <project>-<service>:latest.
    return ('{0}-{1}:latest' -f $cfg.name,$Name)
}
function Add-Env([string]$Name, [hashtable]$Env) {
    $public = @{}; $private = @{}
    foreach ($k in $Env.Keys) {
        $v = [string]$Env[$k]
        if ($k -match '(?i)PASSWORD|SECRET|TOKEN(?!_URI$|_URL$|_ENABLED$)|PRIVATE|CREDENTIAL|PASS$|PWD|SPRING_APPLICATION_JSON|(^|_)KEY$' -or $v -match '://[^/\s]+@') {
            $private[$k] = $v
        } else { $public[$k] = $v }
    }
    Apply-Object @{ apiVersion='v1'; kind='ConfigMap'; metadata=@{name="$Name-config";namespace=$Namespace}; data=$public }
    # Use base64 only for transport to Kubernetes. This is not encryption.
    $encoded = @{}
    foreach ($k in $private.Keys) { $encoded[$k] = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes([string]$private[$k])) }
    Apply-Object @{ apiVersion='v1'; kind='Secret'; metadata=@{name="$Name-secret";namespace=$Namespace}; type='Opaque';data=$encoded }
}
function Add-FileSecret([string]$Name, [string]$Key, [string]$Path) {
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { throw "Missing required private configuration file: $Name" }
    $bytes = [IO.File]::ReadAllBytes((Resolve-Path -LiteralPath $Path).Path)
    if ($bytes.Length -gt 1000000) { throw "$Name exceeds the size allowed for this deployment method." }
    $data = @{}; $data[$Key] = [Convert]::ToBase64String($bytes)
    Apply-Object @{apiVersion='v1';kind='Secret';metadata=@{name=$Name;namespace=$Namespace};type='Opaque';data=$data}
}
function Add-Storage([string]$Name, [string]$Size) {
    Apply-Object (New-ObjectManifest 'v1' 'PersistentVolumeClaim' $Name @{accessModes=@('ReadWriteOnce');resources=@{requests=@{storage=$Size}}})
}
function Port([string]$Name,[int]$Number) { return @{name=$Name;port=$Number;targetPort=$Number;protocol='TCP'} }
function Add-Service([string]$Name,[array]$Ports,[string]$Selector='') {
    if (-not $Selector) { $Selector = $Name }
    Apply-Object (New-ObjectManifest 'v1' 'Service' $Name @{type='ClusterIP';selector=@{app=$Selector};ports=$Ports})
}
function Probe-Http([string]$Path,[int]$Port,[int]$Failures,[int]$Period=5) {
    return @{httpGet=@{path=$Path;port=$Port;scheme='HTTP'};periodSeconds=$Period;timeoutSeconds=3;failureThreshold=$Failures}
}
function Probe-Tcp([int]$Port,[int]$Failures,[int]$Period=5) {
    return @{tcpSocket=@{port=$Port};periodSeconds=$Period;timeoutSeconds=3;failureThreshold=$Failures}
}
function Probe-Exec([array]$Command,[int]$Failures,[int]$Period=5) {
    return @{exec=@{command=$Command};periodSeconds=$Period;timeoutSeconds=5;failureThreshold=$Failures}
}
function Add-Deployment {
    param([string]$Name,[string]$Image,[int]$Replicas,[array]$Ports,[hashtable]$Env,
        [hashtable]$Startup,[hashtable]$Readiness,[hashtable]$Liveness,
        [string]$Memory='768Mi',[string]$RequestMemory='256Mi',[string]$Cpu='1500m',
        [array]$ContainerArgs=@(),[array]$ContainerCommand=@(),[array]$Volumes=@(),[array]$Mounts=@(),
        [string]$Strategy='RollingUpdate',[hashtable]$PodSecurityContext=@{},[string]$Hostname='')
    Add-Env $Name $Env
    $container = @{
        name=$Name; image=$Image; imagePullPolicy='IfNotPresent';
        ports=@($Ports | ForEach-Object { @{name=$_.name;containerPort=$_.targetPort;protocol='TCP'} });
        envFrom=@(@{configMapRef=@{name="$Name-config"}},@{secretRef=@{name="$Name-secret"}});
        resources=@{requests=@{cpu='100m';memory=$RequestMemory};limits=@{cpu=$Cpu;memory=$Memory}};
        startupProbe=$Startup;readinessProbe=$Readiness;livenessProbe=$Liveness
    }
    if ($ContainerArgs.Count -gt 0) { $container.args=$ContainerArgs }
    if ($ContainerCommand.Count -gt 0) { $container.command=$ContainerCommand }
    if ($Mounts.Count -gt 0) { $container.volumeMounts=$Mounts }
    $pod = @{containers=@($container);terminationGracePeriodSeconds=30}
    if ($Volumes.Count -gt 0) { $pod.volumes=$Volumes }
    if ($PodSecurityContext.Count -gt 0) { $pod.securityContext=$PodSecurityContext }
    if ($Hostname) { $pod.hostname=$Hostname }
    $spec = @{replicas=$Replicas;selector=@{matchLabels=@{app=$Name}};strategy=@{type=$Strategy};template=@{metadata=@{labels=@{app=$Name;'app.kubernetes.io/part-of'='sidis'}};spec=$pod}}
    if ($Strategy -eq 'RollingUpdate') { $spec.strategy.rollingUpdate=@{maxUnavailable=0;maxSurge=1} }
    Apply-Object (New-ObjectManifest 'apps/v1' 'Deployment' $Name $spec)
}
function Add-Database([string]$Name) {
    $envMap = Get-Environment $Name
    if ($Name -eq 'postgres') {
        $flightEnv = Get-Environment 'flight-blue'
        $dbUrl = [string]$flightEnv.FLIGHT_DB_URL
        if ($dbUrl -match '^jdbc:postgresql://postgres(?::[0-9]+)?/([A-Za-z0-9_]+)(?:\?.*)?$') {
            $envMap.POSTGRES_DB = $Matches[1]
        } else { throw 'FLIGHT_DB_URL must point to the postgres service and specify a database.' }
    }
    if (-not $envMap.POSTGRES_DB -or -not $envMap.POSTGRES_USER -or -not $envMap.POSTGRES_PASSWORD) { throw "Incomplete database configuration for $Name" }
    $ports = @(Port 'postgres' 5432)
    Add-Storage "$Name-data" '2Gi'
    Add-Service $Name $ports
    $check = @('sh','-c','pg_isready -U "$POSTGRES_USER" -d "$POSTGRES_DB"')
    Add-Deployment -Name $Name -Image (Get-Image $Name) -Replicas 1 -Ports $ports -Env $envMap `
        -Startup (Probe-Exec $check 60) -Readiness (Probe-Exec $check 3) -Liveness (Probe-Exec $check 6 10) `
        -Memory '512Mi' -RequestMemory '128Mi' -Strategy Recreate `
        -Volumes @(@{name='data';persistentVolumeClaim=@{claimName="$Name-data"}}) `
        -Mounts @(@{name='data';mountPath='/var/lib/postgresql/data'})
}
function Add-Rabbit {
    $envMap = Get-Environment 'rabbitmq'
    $flight = Get-Environment 'flight-blue'
    $vhost = $flight.SPRING_RABBITMQ_VIRTUAL_HOST
    if (-not $vhost) { $vhost='/' }
    foreach ($n in @('flight-green','aircraft-maintenance','airports-routes')) {
        $other = Get-Environment $n
        $otherVhost = $other.SPRING_RABBITMQ_VIRTUAL_HOST
        if (-not $otherVhost) { $otherVhost='/' }
        if ($otherVhost -ne $vhost) { throw "RabbitMQ vhost mismatch: $n" }
    }
    if (-not $envMap.RABBITMQ_DEFAULT_USER -or -not $envMap.RABBITMQ_DEFAULT_PASS) { throw 'RabbitMQ credentials are missing.' }
    $envMap.RABBITMQ_DEFAULT_VHOST = $vhost
    $envMap.RABBITMQ_NODENAME = 'rabbit@rabbitmq'
    $ports = @(Port 'amqp' 5672; Port 'management' 15672)
    Add-Storage 'rabbitmq-data' '2Gi'
    Add-Service 'rabbitmq' $ports
    Add-Deployment -Name 'rabbitmq' -Image (Get-Image 'rabbitmq') -Replicas 1 -Ports $ports -Env $envMap `
        -Startup (Probe-Exec @('rabbitmq-diagnostics','-q','ping') 60) `
        -Readiness (Probe-Exec @('rabbitmq-diagnostics','-q','check_running') 3 10) `
        -Liveness (Probe-Exec @('rabbitmq-diagnostics','-q','ping') 6 15) `
        -Memory '768Mi' -RequestMemory '256Mi' -Strategy Recreate -Hostname 'rabbitmq' `
        -Volumes @(@{name='data';persistentVolumeClaim=@{claimName='rabbitmq-data'}}) `
        -Mounts @(@{name='data';mountPath='/var/lib/rabbitmq'})
}
function Add-Keycloak {
    $envMap = Get-Environment 'keycloak'
    if (-not $envMap.KC_BOOTSTRAP_ADMIN_USERNAME) { $envMap.KC_BOOTSTRAP_ADMIN_USERNAME='admin' }
    if (-not $envMap.KC_BOOTSTRAP_ADMIN_PASSWORD) {
        $secure = Read-Host 'Set a local Kubernetes Keycloak admin password' -AsSecureString
        $ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
        try { $envMap.KC_BOOTSTRAP_ADMIN_PASSWORD = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr) }
        finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr) }
        if (-not $envMap.KC_BOOTSTRAP_ADMIN_PASSWORD) { throw 'Admin password cannot be empty.' }
    }
    Add-FileSecret 'keycloak-realm' 'sidis-realm.json' $RealmFile
    $svc = Get-ServiceConfig 'keycloak'
    $cmd = @($svc.command | Where-Object { $_ -ne '--import-realm' })
    if ($cmd.Count -eq 0) { $cmd=@('start-dev','--hostname=http://localhost:8090') }
    if ($cmd[0] -ne 'start-dev') { throw 'Expected the working Compose Keycloak start-dev command.' }
    $cmd += '--import-realm'
    $ports = @(Port 'http' 8080)
    Add-Storage 'keycloak-data' '2Gi'
    Add-Service 'keycloak' $ports
    Add-Deployment -Name 'keycloak' -Image (Get-Image 'keycloak') -Replicas 1 -Ports $ports -Env $envMap `
        -ContainerArgs $cmd -Startup (Probe-Tcp 8080 120) -Readiness (Probe-Http '/realms/sidis/.well-known/openid-configuration' 8080 3) `
        -Liveness (Probe-Tcp 8080 6 10) -Memory '1024Mi' -RequestMemory '384Mi' -Strategy Recreate `
        -PodSecurityContext @{fsGroup=1000} `
        -Volumes @(@{name='data';persistentVolumeClaim=@{claimName='keycloak-data'}},@{name='realm';secret=@{secretName='keycloak-realm'}}) `
        -Mounts @(@{name='data';mountPath='/opt/keycloak/data'},@{name='realm';mountPath='/opt/keycloak/data/import';readOnly=$true})
}
function Add-Jaeger {
    $svc = Get-ServiceConfig 'jaeger'
    $ports = @(Port 'ui' 16686; Port 'otlp-grpc' 4317; Port 'otlp-http' 4318; Port 'zipkin' 9411)
    Add-Service 'jaeger' $ports
    Add-Deployment -Name 'jaeger' -Image (Get-Image 'jaeger') -Replicas 1 -Ports $ports -Env (Get-Environment 'jaeger') `
        -ContainerArgs @($svc.command | Where-Object { $null -ne $_ }) `
        -Startup (Probe-Tcp 16686 60) -Readiness (Probe-Tcp 16686 3) -Liveness (Probe-Tcp 16686 6 10) `
        -Memory '512Mi' -RequestMemory '128Mi'
}
function Add-Application([string]$Name,[int]$Port,[int]$Replicas,[int]$ManagementPort=$Port) {
    $envMap = Get-Environment $Name
    if ($Name.StartsWith('flight-')) {
        $aircraftSecret = Get-RealmClientSecret 'sidis-flight-aircraft'
        if (-not $aircraftSecret) { $aircraftSecret = $envMap.FLIGHT_AIRCRAFT_OAUTH_CLIENT_SECRET }
        if (-not $aircraftSecret) { throw 'Missing sidis-flight-aircraft OAuth client credential.' }
        $envMap.FLIGHT_AIRCRAFT_OAUTH_CLIENT_SECRET = $aircraftSecret
        # SPRING_APPLICATION_JSON has higher precedence; keep its actual value
        # coherent with the Secret used by the application.
        if ($envMap.SPRING_APPLICATION_JSON) {
            $settings = ConvertFrom-Json -InputObject $envMap.SPRING_APPLICATION_JSON
            $prop = 'spring.security.oauth2.client.registration.aircraft.client-secret'
            if ($null -ne $settings.PSObject.Properties[$prop]) {
                $settings.PSObject.Properties[$prop].Value = $aircraftSecret
            } else { $settings | Add-Member -NotePropertyName $prop -NotePropertyValue $aircraftSecret }
            $envMap.SPRING_APPLICATION_JSON = ConvertTo-Json -InputObject $settings -Depth 100 -Compress
        }
        $peerSecret = Get-RealmClientSecret 'flight-operations-service'
        if ($peerSecret) { $envMap.FLIGHT_OAUTH_CLIENT_SECRET = $peerSecret }
    }
    $envMap.MANAGEMENT_ENDPOINT_HEALTH_PROBES_ENABLED='true'
    if (-not $envMap.MANAGEMENT_ENDPOINT_HEALTH_GROUP_READINESS_INCLUDE) { $envMap.MANAGEMENT_ENDPOINT_HEALTH_GROUP_READINESS_INCLUDE='readinessState,db,rabbit' }
    if ($Name.StartsWith('flight-') -and -not $envMap.JAVA_TOOL_OPTIONS) { $envMap.JAVA_TOOL_OPTIONS='-XX:MaxRAMPercentage=55.0' }
    $ports = @(Port 'http' $Port)
    if ($ManagementPort -ne $Port) { $ports += (Port 'management' $ManagementPort) }
    Add-Service $Name $ports
    Add-Deployment -Name $Name -Image (Get-Image $Name) -Replicas $Replicas -Ports $ports -Env $envMap `
        -Startup (Probe-Http '/actuator/health/liveness' $ManagementPort 90) `
        -Readiness (Probe-Http '/actuator/health/readiness' $ManagementPort 3) `
        -Liveness (Probe-Http '/actuator/health/liveness' $ManagementPort 6 10)
}
function Add-Prometheus {
    Write-Host 'Preparing Prometheus configuration and OAuth credential...'
    $svc = Get-ServiceConfig 'prometheus'
    $config = @($svc.volumes | Where-Object { $_.target -eq '/etc/prometheus/prometheus.yml' })
    if ($config.Count -ne 1 -or -not (Test-Path -LiteralPath $config[0].source -PathType Leaf)) { throw 'Cannot locate Compose Prometheus configuration.' }
    $configText = Get-Content -LiteralPath $config[0].source -Raw
    if ($configText -match '(?im)^\s*(client_secret|password|bearer_token)\s*:') { throw 'Prometheus configuration contains inline credentials; move credentials to secrets first.' }
    Apply-Object @{apiVersion='v1';kind='ConfigMap';metadata=@{name='prometheus-config-file';namespace=$Namespace};data=@{'prometheus.yml'=$configText}}
    $vols = @(@{name='config';configMap=@{name='prometheus-config-file'}},@{name='data';persistentVolumeClaim=@{claimName='prometheus-data'}})
    $mounts = @(@{name='config';mountPath='/etc/prometheus/prometheus.yml';subPath='prometheus.yml';readOnly=$true},@{name='data';mountPath='/prometheus'})
    if ($configText -match 'prometheus_client_secret') {
        $monitorSecret = Get-RealmClientSecret 'sidis-prometheus'
        if ($monitorSecret) { Add-TextSecret 'prometheus-oauth' 'prometheus_client_secret' $monitorSecret }
        else {
            $secret = $cfg.secrets.PSObject.Properties['prometheus_client_secret']
            if ($null -eq $secret -or -not $secret.Value.file) { throw 'Compose prometheus_client_secret file is missing.' }
            Add-FileSecret 'prometheus-oauth' 'prometheus_client_secret' $secret.Value.file
        }
        $vols += @{name='oauth';secret=@{secretName='prometheus-oauth'}}
        $mounts += @{name='oauth';mountPath='/run/secrets';readOnly=$true}
    }
    Add-Storage 'prometheus-data' '2Gi'
    $ports = @(Port 'http' 9090)
    Add-Service 'prometheus' $ports
    Add-Deployment -Name 'prometheus' -Image (Get-Image 'prometheus') -Replicas 1 -Ports $ports -Env (Get-Environment 'prometheus') `
        -ContainerArgs @($svc.command | Where-Object { $null -ne $_ }) `
        -Startup (Probe-Http '/-/healthy' 9090 60) -Readiness (Probe-Http '/-/ready' 9090 3) -Liveness (Probe-Http '/-/healthy' 9090 6 10) `
        -Memory '512Mi' -RequestMemory '128Mi' -Strategy Recreate -PodSecurityContext @{fsGroup=65534} -Volumes $vols -Mounts $mounts
}

# Validate prerequisites before applying anything.
if ($Phase -in @('Infrastructure','All')) {
    if (-not $RealmFile -or -not (Test-Path -LiteralPath $RealmFile -PathType Leaf)) { throw 'Pass -RealmFile pointing at the private exported sidis realm.' }
}
# Create namespace only if missing; do not touch another namespace.
$existing = kubectl --context $context get namespace $Namespace --ignore-not-found -o name
if ($LASTEXITCODE -ne 0) { throw 'Cannot access Kubernetes.' }
if (-not $existing) { kubectl --context $context create namespace $Namespace; if ($LASTEXITCODE -ne 0) { throw 'Namespace creation failed.' } }
if ($Phase -in @('Infrastructure','All')) {
    foreach ($name in @('postgres','postgres-aircraft','postgres-airports')) { Add-Database $name }
    Add-Rabbit
    Add-Keycloak
    Add-Jaeger
}
if ($Phase -in @('Applications','All')) {
    # Wait until the initial databases, broker and realm are healthy.
    foreach ($name in @('postgres','postgres-aircraft','postgres-airports','rabbitmq','keycloak','jaeger')) {
        kubectl --context $context -n $Namespace rollout status "deployment/$name" --timeout=600s
        if ($LASTEXITCODE -ne 0) { throw "Infrastructure not ready: $name" }
    }
    # First start one instance per application on an empty database. Once
    # Hibernate/Flyway has finished, start the other instance(s).
    foreach ($app in @(
        @{Name='aircraft-maintenance';Port=8081;Management=9081;Replicas=2},
        @{Name='airports-routes';Port=8083;Management=8083;Replicas=2},
        @{Name='flight-blue';Port=8080;Management=8080;Replicas=2},
        @{Name='flight-green';Port=8080;Management=8080;Replicas=$GreenReplicas}
    )) {
        $exists = kubectl --context $context -n $Namespace get deployment $app.Name --ignore-not-found -o name
        if ($LASTEXITCODE -ne 0) { throw 'Cannot inspect application deployment.' }
        if (-not $exists) {
            Add-Application $app.Name $app.Port 1 $app.Management
            kubectl --context $context -n $Namespace rollout status "deployment/$($app.Name)" --timeout=600s
            if ($LASTEXITCODE -ne 0) { throw "Initial application not ready: $($app.Name)" }
            if ($app.Replicas -gt 1) {
                kubectl --context $context -n $Namespace scale "deployment/$($app.Name)" "--replicas=$($app.Replicas)"
                if ($LASTEXITCODE -ne 0) { throw "Could not scale $($app.Name)" }
            }
        } else {
            $existingReplicas = kubectl --context $context -n $Namespace get deployment $app.Name -o jsonpath='{.spec.replicas}'
            Add-Application $app.Name $app.Port ([int]$existingReplicas) $app.Management
        }
        kubectl --context $context -n $Namespace rollout status "deployment/$($app.Name)" --timeout=600s
        if ($LASTEXITCODE -ne 0) { throw "Application not ready: $($app.Name)" }
    }
    # Do not silently reset the active color on a subsequent invocation.
    $active = kubectl --context $context -n $Namespace get service flight-operations --ignore-not-found -o name
    if ($LASTEXITCODE -ne 0) { throw 'Cannot inspect active service.' }
    if (-not $active) { Add-Service 'flight-operations' @(Port 'http' 8080) 'flight-blue' }
}
if ($Phase -in @('Monitoring','All','Applications')) {
    Add-Prometheus
}
kubectl --context $context -n $Namespace get deployments,pods,services,pvc
if ($LASTEXITCODE -ne 0) { throw 'Cannot list namespace status.' }
