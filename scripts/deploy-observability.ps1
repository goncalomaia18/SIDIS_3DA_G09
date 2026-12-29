# Grafana, Loki, Fluent Bit e alertas no Kubernetes. Correr na raiz do projeto, depois do deploy-k8s.ps1.
param([string]$Namespace = 'sidis-g09')
$ErrorActionPreference = 'Stop'
$OutputEncoding = New-Object System.Text.UTF8Encoding($false)

function Apply-Yaml([string]$Yaml) {
    $Yaml | kubectl apply -n $Namespace -f -
    if ($LASTEXITCODE -ne 0) { throw 'kubectl apply falhou, ve o erro acima' }
}
function Apply-ConfigMap([string]$Name, [string[]]$From) {
    $a = @($From | ForEach-Object { "--from-file=$_" })
    $yaml = kubectl create configmap $Name -n $Namespace @a --dry-run=client -o yaml | Out-String
    if ($LASTEXITCODE -ne 0) { throw "Nao consegui criar o ConfigMap $Name" }
    Apply-Yaml $yaml
}

$promYml = @'
rule_files:
  - /etc/prometheus/alerts.yml

global:
  scrape_interval: 15s

scrape_configs:
  - job_name: "flight-operations"
    metrics_path: "/actuator/prometheus"
    oauth2:
      client_id: "sidis-prometheus"
      client_secret_file: "/run/secrets/prometheus_client_secret"
      token_url: "http://keycloak:8080/realms/sidis/protocol/openid-connect/token"
    dns_sd_configs:
      - { names: ["flight-blue-pods", "flight-green-pods"], type: A, port: 8080 }
  - job_name: "airports-routes"
    metrics_path: "/actuator/prometheus"
    oauth2:
      client_id: "sidis-prometheus"
      client_secret_file: "/run/secrets/prometheus_client_secret"
      token_url: "http://keycloak:8080/realms/sidis/protocol/openid-connect/token"
    dns_sd_configs:
      - { names: ["airports-routes-pods"], type: A, port: 8083 }
  - job_name: "aircraft-maintenance"
    metrics_path: "/actuator/prometheus"
    dns_sd_configs:
      - { names: ["aircraft-maintenance-pods"], type: A, port: 9081 }
  - job_name: "rabbitmq"
    metrics_path: "/metrics/detailed"
    params:
      family: ["queue_coarse_metrics"]
    static_configs:
      - targets: ["rabbitmq:15692"]
'@

$obsYaml = @'
apiVersion: v1
kind: Secret
metadata: { name: grafana-secret }
data:
  GF_SECURITY_ADMIN_PASSWORD: __GRAFANA_PASSWORD__
---
apiVersion: apps/v1
kind: Deployment
metadata: { name: loki }
spec:
  replicas: 1
  selector: { matchLabels: { app: loki } }
  template:
    metadata: { labels: { app: loki } }
    spec:
      containers:
        - name: loki
          image: grafana/loki:3.5.0
          ports: [ { containerPort: 3100 } ]
          readinessProbe: { httpGet: { path: /ready, port: 3100 }, initialDelaySeconds: 15, periodSeconds: 5 }
          livenessProbe: { tcpSocket: { port: 3100 }, initialDelaySeconds: 30, periodSeconds: 15 }
          resources:
            requests: { cpu: 50m, memory: 128Mi }
            limits: { cpu: 500m, memory: 512Mi }
---
apiVersion: v1
kind: Service
metadata: { name: loki }
spec:
  selector: { app: loki }
  ports: [ { port: 3100, targetPort: 3100 } ]
---
apiVersion: v1
kind: ConfigMap
metadata: { name: fluent-bit-config }
data:
  fluent-bit.conf: |
    [SERVICE]
        Flush        1
        Log_Level    info

    [INPUT]
        Name              tail
        Path              /var/log/containers/flight-*___NAMESPACE___*.log,/var/log/containers/airports-routes-*___NAMESPACE___*.log,/var/log/containers/aircraft-maintenance-*___NAMESPACE___*.log
        multiline.parser  cri
        Tag               sidis.<container>.<pod>
        Tag_Regex         (?<pod>[^_/]+)_(?<namespace>[^_]+)_(?<container>.+)-[a-z0-9]{64}\.log$
        Refresh_Interval  5

    [OUTPUT]
        Name             loki
        Match            sidis.*
        Host             loki
        Port             3100
        Labels           job=sidis, service=$TAG[1], pod=$TAG[2]
        Remove_Keys      time, stream, logtag, _p
        Drop_Single_Key  raw
---
apiVersion: apps/v1
kind: DaemonSet
metadata: { name: fluent-bit }
spec:
  selector: { matchLabels: { app: fluent-bit } }
  template:
    metadata: { labels: { app: fluent-bit } }
    spec:
      containers:
        - name: fluent-bit
          image: fluent/fluent-bit:4.0.3
          command: [ "/fluent-bit/bin/fluent-bit", "-c", "/fluent-bit/etc/fluent-bit.conf" ]
          resources:
            requests: { cpu: 25m, memory: 32Mi }
            limits: { cpu: 200m, memory: 128Mi }
          volumeMounts:
            - { name: config, mountPath: /fluent-bit/etc/fluent-bit.conf, subPath: fluent-bit.conf }
            - { name: logs, mountPath: /var/log, readOnly: true }
      volumes:
        - { name: config, configMap: { name: fluent-bit-config } }
        - { name: logs, hostPath: { path: /var/log } }
---
apiVersion: v1
kind: Service
metadata: { name: flight-blue-pods }
spec: { clusterIP: None, selector: { app: flight-blue } }
---
apiVersion: v1
kind: Service
metadata: { name: flight-green-pods }
spec: { clusterIP: None, selector: { app: flight-green } }
---
apiVersion: v1
kind: Service
metadata: { name: airports-routes-pods }
spec: { clusterIP: None, selector: { app: airports-routes } }
---
apiVersion: v1
kind: Service
metadata: { name: aircraft-maintenance-pods }
spec: { clusterIP: None, selector: { app: aircraft-maintenance } }
---
apiVersion: apps/v1
kind: Deployment
metadata: { name: grafana }
spec:
  replicas: 1
  selector: { matchLabels: { app: grafana } }
  template:
    metadata: { labels: { app: grafana } }
    spec:
      containers:
        - name: grafana
          image: grafana/grafana:12.4.0
          ports: [ { containerPort: 3000 } ]
          envFrom: [ { secretRef: { name: grafana-secret } } ]
          readinessProbe: { httpGet: { path: /api/health, port: 3000 }, initialDelaySeconds: 10, periodSeconds: 5 }
          livenessProbe: { httpGet: { path: /api/health, port: 3000 }, initialDelaySeconds: 60, periodSeconds: 15 }
          resources:
            requests: { cpu: 50m, memory: 128Mi }
            limits: { cpu: 500m, memory: 512Mi }
          volumeMounts:
            - { name: datasources, mountPath: /etc/grafana/provisioning/datasources }
            - { name: providers, mountPath: /etc/grafana/provisioning/dashboards }
            - { name: dashboards, mountPath: /var/lib/grafana/dashboards }
      volumes:
        - { name: datasources, configMap: { name: grafana-datasources } }
        - { name: providers, configMap: { name: grafana-providers } }
        - { name: dashboards, configMap: { name: grafana-dashboards } }
---
apiVersion: v1
kind: Service
metadata: { name: grafana }
spec:
  selector: { app: grafana }
  ports: [ { port: 3000, targetPort: 3000 } ]
'@

$cfg = docker compose -f docker-compose.assignment3.yml config --format json | Out-String | ConvertFrom-Json
if ($LASTEXITCODE -ne 0) { throw 'Nao consegui ler o docker-compose' }
$pass = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes([string]$cfg.services.grafana.environment.GF_SECURITY_ADMIN_PASSWORD))

$promFile = Join-Path $env:TEMP 'sidis-prometheus.yml'
[IO.File]::WriteAllText($promFile, $promYml)
Apply-ConfigMap 'grafana-datasources' 'monitoring/grafana/provisioning/datasources'
Apply-ConfigMap 'grafana-providers' 'monitoring/grafana/provisioning/dashboards'
Apply-ConfigMap 'grafana-dashboards' 'monitoring/grafana/dashboards'
Apply-ConfigMap 'prometheus-config-file' "prometheus.yml=$promFile", 'alerts.yml=monitoring/alerts.yml'

Apply-Yaml $obsYaml.Replace('__NAMESPACE__', $Namespace).Replace('__GRAFANA_PASSWORD__', $pass)

# Prometheus: montar as regras de alerta. RabbitMQ: expor a porta das metricas.
$patch = Join-Path $env:TEMP 'sidis-patch.yaml'
[IO.File]::WriteAllText($patch, @'
spec:
  template:
    spec:
      containers:
        - name: prometheus
          volumeMounts:
            - name: config
              mountPath: /etc/prometheus/alerts.yml
              subPath: alerts.yml
              readOnly: true
'@)
kubectl patch deployment prometheus -n $Namespace --patch-file $patch
if ($LASTEXITCODE -ne 0) { throw 'patch do prometheus falhou' }
[IO.File]::WriteAllText($patch, @'
spec:
  ports:
    - name: metrics
      port: 15692
      targetPort: 15692
      protocol: TCP
'@)
kubectl patch service rabbitmq -n $Namespace --patch-file $patch
if ($LASTEXITCODE -ne 0) { throw 'patch do rabbitmq falhou' }

kubectl rollout restart deployment/prometheus deployment/grafana -n $Namespace
foreach ($d in 'loki', 'prometheus', 'grafana') {
    kubectl rollout status "deployment/$d" -n $Namespace --timeout=300s
    if ($LASTEXITCODE -ne 0) { throw "$d nao arrancou" }
}
kubectl rollout status daemonset/fluent-bit -n $Namespace --timeout=300s
if ($LASTEXITCODE -ne 0) { throw 'fluent-bit nao arrancou' }
Write-Host "`nPRONTO. Grafana: kubectl -n $Namespace port-forward svc/grafana 3000:3000" -ForegroundColor Green