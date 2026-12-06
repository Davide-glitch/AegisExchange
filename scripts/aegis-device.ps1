<#
.SYNOPSIS
  Starts AegisExchange on 1, 2 or 3 laptops. setup.bat is the same on every laptop; only the
  start script differs.

  Solo (1 laptop): everything, Docker + all 12 Java nodes + Ollama        start-solo.bat
  2 laptops:
    Device A = GPU laptop: Ollama + AI & SecOps plane (Node-5, 6, 7, 8) + Node-1B + Node-3C
    Device B = core hub:   Docker (Redpanda, PostgreSQL, Nginx gateway) + Node-1A, 2, 3A, 3B, 4, 9
  3 laptops:
    Device A = GPU laptop: Ollama + Node-5, 6, 7, 8 + Node-3C
    Device B = core hub:   Docker + Node-1A, 2, 3A, 4
    Device C = edge:       Node-1B, Node-3B, Node-9 (dashboard)

  Start Device B first, then the others. Use -Role check on any laptop to see the whole cluster.
  Called by start-solo.bat, start-device-A.bat, start-device-B.bat, start-device-C.bat and
  check-cluster.bat.

.PARAMETER Role         solo, A, B, C or check
.PARAMETER Reconfigure  ask for the number of laptops and the IP addresses again
.PARAMETER NoBrowser    do not open the dashboard at the end
.PARAMETER SkipFirewall do not create the inbound firewall rule (e.g. rehearsing all roles on one laptop)
#>
param(
    [Parameter(Mandatory = $true)][ValidateSet('solo', 'A', 'B', 'C', 'check')][string]$Role,
    [switch]$Reconfigure,
    [switch]$NoBrowser,
    [switch]$SkipFirewall
)

# 'Continue', not 'Stop': in Windows PowerShell 5.1 'Stop' turns any stderr output of docker
# (including normal progress messages) into a fatal error. Failures are checked explicitly.
$ErrorActionPreference = 'Continue'
$Root = Split-Path -Parent $PSScriptRoot
Set-Location $Root
$EnvFile = Join-Path $Root 'devices.env'
$NodeEnvFile = Join-Path $Root 'node-env.cmd'
$NginxTemplate = Join-Path $Root 'nginx\nginx.2devices.template.conf'
$NginxGenerated = Join-Path $Root 'nginx\nginx.2devices.conf'
$OllamaModel = 'qwen3:8b'

# Every Java node: start-node.bat id, port, name, module (for the jar check)
$AllNodes = @{
    'node-1a' = @{ Id = 'node-1a'; Port = 8081; Name = 'Node-1A Ingestion';    Module = 'order-ingestion-service' }
    'node-1b' = @{ Id = 'node-1b'; Port = 8082; Name = 'Node-1B Ingestion';    Module = 'order-ingestion-service' }
    'node-2'  = @{ Id = 'node-2';  Port = 8083; Name = 'Node-2  Wallet + auth'; Module = 'account-wallet-service' }
    'node-3a' = @{ Id = 'node-3a'; Port = 8084; Name = 'Node-3A Matching';     Module = 'matching-engine-service' }
    'node-3b' = @{ Id = 'node-3b'; Port = 8085; Name = 'Node-3B Matching';     Module = 'matching-engine-service' }
    'node-3c' = @{ Id = 'node-3c'; Port = 8086; Name = 'Node-3C Matching';     Module = 'matching-engine-service' }
    'node-4'  = @{ Id = 'node-4';  Port = 8087; Name = 'Node-4  Market data';  Module = 'market-data-service' }
    'node-5'  = @{ Id = 'node-5';  Port = 8088; Name = 'Node-5  Surveillance'; Module = 'surveillance-risk-service' }
    'node-6'  = @{ Id = 'node-6';  Port = 8089; Name = 'Node-6  Governance';   Module = 'enforcement-governance-service' }
    'node-7'  = @{ Id = 'node-7';  Port = 8090; Name = 'Node-7  MCP server';   Module = 'aegis-mcp-server' }
    'node-8'  = @{ Id = 'node-8';  Port = 8091; Name = 'Node-8  SecOps agent'; Module = 'autonomous-secops-agent' }
    'node-9'  = @{ Id = 'node-9';  Port = 8092; Name = 'Node-9  Dashboard';    Module = 'aegis-client-suite' }
}
# Which laptop runs which node, for 2 and for 3 laptops (start order: Node-2 first on B)
$Placement = @{
    '2' = @{
        'A' = @('node-5', 'node-6', 'node-7', 'node-8', 'node-1b', 'node-3c')
        'B' = @('node-2', 'node-1a', 'node-3a', 'node-3b', 'node-4', 'node-9')
    }
    '3' = @{
        'A' = @('node-5', 'node-6', 'node-7', 'node-8', 'node-3c')
        'B' = @('node-2', 'node-1a', 'node-3a', 'node-4')
        'C' = @('node-1b', 'node-3b', 'node-9')
    }
}
# Solo: all 12 Java nodes on this laptop, Node-2 first (it creates the accounts and signs tokens)
$SoloOrder = @('node-2', 'node-1a', 'node-1b', 'node-3a', 'node-3b', 'node-3c', 'node-4', 'node-5',
               'node-6', 'node-7', 'node-8', 'node-9')
# Docker infrastructure on Device B (PostgreSQL stays local to B, so it is not exposed)
$InfraB = @(
    @{ Port = 19092; Name = 'Redpanda (Kafka)' },
    @{ Port = 8080;  Name = 'Node-0  Nginx gateway' }
)
# Inbound ports each laptop accepts from the others (the same rule serves 2 and 3 laptops)
$FirewallPorts = @{
    'A' = @(8082, 8086, 8088, 8089, 8090, 8091)
    'B' = @(8080, 8081, 8083, 8084, 8085, 8087, 8092, 19092)
    'C' = @(8082, 8085, 8092)
}

# ---------------------------------------------------------------------------------------------
function Write-Step($text) { Write-Host ''; Write-Host "=== $text ===" -ForegroundColor Cyan }
function Write-Ok($text)   { Write-Host "  OK    $text" -ForegroundColor Green }
function Write-Note($text) { Write-Host "  NOTE  $text" -ForegroundColor Yellow }
function Stop-WithError($text) {
    Write-Host ''
    Write-Host "ERROR: $text" -ForegroundColor Red
    exit 1
}

function Get-LocalIps {
    Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
        Where-Object { $_.IPAddress -notlike '127.*' -and $_.IPAddress -notlike '169.254.*' } |
        ForEach-Object { $_.IPAddress }
}

function Get-LanIp {
    # The adapter with a default gateway is the Wi-Fi / hotspot one; skip Docker / WSL / VM adapters
    $cfg = Get-NetIPConfiguration -ErrorAction SilentlyContinue | Where-Object {
        $_.IPv4DefaultGateway -and $_.NetAdapter.Status -eq 'Up' -and
        $_.InterfaceAlias -notmatch 'vEthernet|WSL|Docker|VirtualBox|VMware|Loopback|Bluetooth'
    }
    foreach ($c in $cfg) {
        foreach ($a in $c.IPv4Address) {
            if ($a.IPAddress -and $a.IPAddress -notlike '169.254.*') { return $a.IPAddress }
        }
    }
    return $null
}

function Test-IpText($text) {
    $ip = $null
    return ($text -match '^\d{1,3}(\.\d{1,3}){3}$') -and [System.Net.IPAddress]::TryParse($text, [ref]$ip)
}

function Read-DevicesEnv {
    $values = @{}
    if (Test-Path $EnvFile) {
        foreach ($line in Get-Content $EnvFile) {
            if ($line -match '^\s*([A-Z_]+)\s*=\s*(\S+)\s*$') { $values[$Matches[1]] = $Matches[2] }
        }
    }
    return $values
}

function Save-DevicesEnv($cfg) {
    $text = @(
        '# AegisExchange multi-laptop setup. Every laptop must have the same lines.',
        '# Find an IP with "ipconfig" (Wireless LAN adapter Wi-Fi, IPv4 Address).',
        "DEVICES=$($cfg['DEVICES'])",
        "DEVICE_A_IP=$($cfg['DEVICE_A_IP'])",
        "DEVICE_B_IP=$($cfg['DEVICE_B_IP'])"
    )
    if ($cfg['DEVICES'] -eq '3') { $text += "DEVICE_C_IP=$($cfg['DEVICE_C_IP'])" }
    Set-Content -Path $EnvFile -Value $text -Encoding ASCII
}

function Read-Ip($prompt, $default) {
    while ($true) {
        if ($default) { $answer = Read-Host "$prompt [$default]" } else { $answer = Read-Host $prompt }
        if ([string]::IsNullOrWhiteSpace($answer)) { $answer = $default }
        if ($answer -and (Test-IpText $answer.Trim())) { return $answer.Trim() }
        Write-Host '  Please enter an IPv4 address like 192.168.43.20' -ForegroundColor Yellow
    }
}

function Read-DeviceCount($default) {
    while ($true) {
        $answer = Read-Host "  How many laptops take part (2 or 3)? [$default]"
        if ([string]::IsNullOrWhiteSpace($answer)) { $answer = $default }
        if ($answer -in @('2', '3')) { return $answer }
    }
}

$DeviceLabels = @{
    'A' = 'Device A (the GPU laptop running the AI)'
    'B' = 'Device B (the laptop running Docker)'
    'C' = 'Device C (the third laptop: Node-1B, 3B and the dashboard)'
}

function Get-DeviceConfig($myRole) {
    $cfg = Read-DevicesEnv
    $lanIp = Get-LanIp
    $localIps = @(Get-LocalIps)
    $changed = $false

    if ($myRole -eq 'C') {
        if ($cfg['DEVICES'] -ne '3') { $cfg['DEVICES'] = '3'; $changed = $true }
    } elseif ($Reconfigure -or $cfg['DEVICES'] -notin @('2', '3')) {
        $default = if ($cfg['DEVICES'] -in @('2', '3')) { $cfg['DEVICES'] } else { '2' }
        $cfg['DEVICES'] = Read-DeviceCount $default
        $changed = $true
    }
    $roles = @('A', 'B')
    if ($cfg['DEVICES'] -eq '3') { $roles += 'C' }

    foreach ($r in $roles) {
        $key = "DEVICE_${r}_IP"
        if ($r -eq $myRole) {
            if ($Reconfigure -or -not (Test-IpText $cfg[$key])) {
                Write-Host "This laptop is Device $r."
                $cfg[$key] = Read-Ip '  IP address of THIS laptop' $lanIp
                $changed = $true
            } elseif ($localIps -notcontains $cfg[$key]) {
                Write-Note "devices.env says this laptop is $($cfg[$key]), but it now has $lanIp (new network?)."
                $cfg[$key] = Read-Ip '  IP address of THIS laptop' $lanIp
                $changed = $true
            }
        } elseif ($Reconfigure -or -not (Test-IpText $cfg[$key])) {
            Write-Host 'Run ipconfig on the other laptop and enter its IPv4 address.'
            $cfg[$key] = Read-Ip "  IP address of $($DeviceLabels[$r])" $null
            $changed = $true
        }
    }
    if ($changed) {
        Save-DevicesEnv $cfg
        Write-Note "Saved to devices.env. The other laptops' devices.env must contain the same lines."
    }
    $line = "$($cfg['DEVICES']) laptops: A (AI & SecOps) = $($cfg['DEVICE_A_IP'])    B (core hub) = $($cfg['DEVICE_B_IP'])"
    if ($cfg['DEVICES'] -eq '3') { $line += "    C (edge) = $($cfg['DEVICE_C_IP'])" }
    Write-Ok $line
    return $cfg
}

function Get-RoleNodes($cfg, $r) {
    return @($Placement[$cfg['DEVICES']][$r] | ForEach-Object { $AllNodes[$_] })
}

# Laptop that runs a node, in the current placement
function Get-NodeDevice($cfg, $nodeId) {
    foreach ($r in $Placement[$cfg['DEVICES']].Keys) {
        if ($Placement[$cfg['DEVICES']][$r] -contains $nodeId) { return $r }
    }
    return $null
}

# The dashboard's cluster view: every node with the IP of the laptop that runs it
function Get-ClusterNodesSpec($cfg) {
    $ipB = $cfg['DEVICE_B_IP']
    $items = @("node-0=${ipB}:8080")
    foreach ($id in @('node-1a', 'node-1b', 'node-2', 'node-3a', 'node-3b', 'node-3c', 'node-4', 'node-5',
                      'node-6', 'node-7', 'node-8', 'node-9')) {
        $ip = $cfg["DEVICE_$(Get-NodeDevice $cfg $id)_IP"]
        $items += "$id=${ip}:$($AllNodes[$id].Port)"
    }
    $items += "redpanda=${ipB}:19092"
    # PostgreSQL is not exposed to the network: only list it when the dashboard runs next to it
    if ((Get-NodeDevice $cfg 'node-9') -eq 'B') { $items += 'postgres=localhost:5432' }
    return ($items -join ',')
}

function Test-Port($ip, $port, $timeoutMs = 1500) {
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $async = $client.BeginConnect($ip, $port, $null, $null)
        if ($async.AsyncWaitHandle.WaitOne($timeoutMs)) {
            $client.EndConnect($async)
            return $true
        }
        return $false
    } catch {
        return $false
    } finally {
        $client.Close()
    }
}

function Assert-Jars($nodes) {
    foreach ($module in ($nodes | ForEach-Object { $_.Module } | Sort-Object -Unique)) {
        $jar = Join-Path $Root "$module\target\$module-1.0.0.jar"
        if (-not (Test-Path $jar)) { Stop-WithError "$module\target\$module-1.0.0.jar is missing. Run setup.bat first." }
        if (-not (Test-Path "$jar.original")) {
            Stop-WithError "$module jar is not an executable Spring Boot jar (an IDE probably rebuilt it). Run stop.bat, then setup.bat."
        }
    }
    Write-Ok 'executable jars present'
}

function Assert-PortsFree($nodes) {
    $busy = @()
    foreach ($n in $nodes) {
        $c = Get-NetTCPConnection -LocalPort $n.Port -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($c) {
            $p = Get-Process -Id $c.OwningProcess -ErrorAction SilentlyContinue
            $busy += "  port $($n.Port) ($($n.Name)) is used by $($p.ProcessName) (pid $($c.OwningProcess))"
        }
    }
    if ($busy.Count -gt 0) {
        $busy | ForEach-Object { Write-Host $_ -ForegroundColor Red }
        Stop-WithError 'Ports are already in use. Run stop.bat if these are old AegisExchange nodes, otherwise close those programs.'
    }
    Write-Ok 'node ports are free'
}

function Set-FirewallRule($myRole) {
    $name = "AegisExchange Device $myRole"
    $ports = $FirewallPorts[$myRole]
    $existing = Get-NetFirewallRule -DisplayName $name -ErrorAction SilentlyContinue
    if ($existing) {
        Write-Ok "firewall rule '$name' exists (ports $($ports -join ', '))"
        return
    }
    $portList = $ports -join ','
    $cmd = "New-NetFirewallRule -DisplayName '$name' -Direction Inbound -Protocol TCP -LocalPort $portList " +
           "-Action Allow -Profile Any -RemoteAddress LocalSubnet | Out-Null"
    Write-Note "Opening inbound ports $($ports -join ', ') for the other laptops (local network only). Windows asks for admin rights once."
    try {
        $isAdmin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole(
            [Security.Principal.WindowsBuiltInRole]::Administrator)
        if ($isAdmin) {
            Invoke-Expression $cmd
        } else {
            Start-Process powershell -Verb RunAs -Wait -WindowStyle Hidden -ArgumentList "-NoProfile -Command $cmd"
        }
    } catch {
        Write-Note "Could not create the firewall rule ($($_.Exception.Message))."
    }
    if (Get-NetFirewallRule -DisplayName $name -ErrorAction SilentlyContinue) {
        Write-Ok "firewall rule '$name' created"
    } else {
        Write-Note 'No firewall rule: the other laptops may not reach this one. Re-run and accept the admin prompt.'
    }
}

# Environment of the nodes on this laptop. Also written to node-env.cmd, so start-node.bat
# restarts a single node (e.g. after kill-node.bat in the demo) with the same settings.
function Set-NodeEnvironment($cfg, $myRole) {
    $ipA = $cfg['DEVICE_A_IP']
    $ipB = $cfg['DEVICE_B_IP']
    $vars = [ordered]@{}
    if ($myRole -eq 'B') {
        $vars['KAFKA_SERVERS'] = 'localhost:19092'
        $vars['AUTH_URL'] = 'http://localhost:8083'
        $vars['GATEWAY_URL'] = 'http://localhost:8080'
    } else {
        $vars['KAFKA_SERVERS'] = "${ipB}:19092"
        $vars['AUTH_URL'] = "http://${ipB}:8083"
        $vars['GATEWAY_URL'] = "http://${ipB}:8080"
    }
    # The dashboard (Node-9) reaches the agent on Device A and probes every node
    $vars['AGENT_URL'] = "http://${ipA}:8091"
    $vars['CLUSTER_NODES'] = Get-ClusterNodesSpec $cfg

    $lines = @('@rem Generated by scripts\aegis-device.ps1 for the multi-laptop setup. start-solo.bat and stop.bat delete it.')
    foreach ($k in $vars.Keys) {
        Set-Item -Path "Env:$k" -Value $vars[$k]
        $lines += "set `"$k=$($vars[$k])`""
    }
    Set-Content -Path $NodeEnvFile -Value $lines -Encoding ASCII
    Write-Ok "nodes use Kafka $($vars['KAFKA_SERVERS']) and sign-in $($vars['AUTH_URL']) (saved in node-env.cmd)"
}

# Solo: no multi-laptop settings, every node uses its localhost defaults
function Clear-NodeEnvironment {
    Remove-Item -LiteralPath $NodeEnvFile -Force -ErrorAction SilentlyContinue
    foreach ($k in @('KAFKA_SERVERS', 'AUTH_URL', 'GATEWAY_URL', 'AGENT_URL', 'CLUSTER_NODES')) {
        Remove-Item -Path "Env:$k" -ErrorAction SilentlyContinue
    }
    Write-Ok 'single-laptop settings: every node on localhost'
}

# Docker: Redpanda advertised as $advertisedHost, PostgreSQL, and the gateway with $nginxConf.
# Starts from a clean exchange (fresh topics, database and signing key), and makes Redpanda
# advertise the current address and nginx load the current config.
function Start-Infrastructure($advertisedHost, $nginxConf) {
    & docker info *> $null
    if ($LASTEXITCODE -ne 0) { Stop-WithError 'Docker is not running. Start Docker Desktop and run this again.' }
    Write-Ok 'Docker is running'
    $env:NGINX_CONF = $nginxConf
    $env:KAFKA_ADVERTISED_HOST = $advertisedHost
    & docker compose down *> $null
    & docker compose up -d
    if ($LASTEXITCODE -ne 0) { Stop-WithError 'docker compose up failed.' }

    $deadline = (Get-Date).AddSeconds(120)
    while ((& docker inspect -f '{{.State.Health.Status}}' aegis-postgres-ssot 2>$null) -ne 'healthy') {
        if ((Get-Date) -gt $deadline) { Stop-WithError 'PostgreSQL did not become healthy.' }
        Start-Sleep -Seconds 2
    }
    Write-Ok 'PostgreSQL is healthy'
    $deadline = (Get-Date).AddSeconds(120)
    while (-not ((& docker exec aegis-redpanda-bus rpk topic list 2>$null) -match 'enforcement-events')) {
        if ((Get-Date) -gt $deadline) { Stop-WithError 'Redpanda topics were not created. Check: docker logs aegis-redpanda-init' }
        Start-Sleep -Seconds 2
    }
    Write-Ok "Redpanda topics ready, advertised as ${advertisedHost}:19092"
}

# Ollama with qwen3:8b for the AI agent; starts 'ollama serve' if it is installed but not running
function Test-Ollama {
    $ollamaUp = Test-Port '127.0.0.1' 11434 800
    if (-not $ollamaUp -and (Get-Command ollama -ErrorAction SilentlyContinue)) {
        Start-Process ollama -ArgumentList 'serve' -WindowStyle Hidden
        Start-Sleep -Seconds 4
        $ollamaUp = Test-Port '127.0.0.1' 11434 800
    }
    if ($ollamaUp) {
        $tags = (Invoke-RestMethod -Uri 'http://localhost:11434/api/tags' -TimeoutSec 5).models | ForEach-Object { $_.name }
        if ($tags -contains $OllamaModel) {
            Write-Ok "Ollama is running with $OllamaModel"
            # Load the model onto the GPU now, while RAM is free: loading it later, while the Java
            # nodes start, can fail on a busy laptop and the first audit then falls back to rules.
            # num_ctx must match the agent's (OllamaChatClient), or Ollama loads the model again.
            $warmup = '{"model":"' + $OllamaModel + '","prompt":"","keep_alive":"10m","options":{"num_ctx":8192}}'
            try {
                $sw = [System.Diagnostics.Stopwatch]::StartNew()
                Invoke-RestMethod -Method Post -Uri 'http://localhost:11434/api/generate' -Body $warmup `
                    -ContentType 'application/json' -TimeoutSec 180 | Out-Null
                Write-Ok ("$OllamaModel loaded on the GPU (warm-up {0:N0} s)" -f $sw.Elapsed.TotalSeconds)
            } catch {
                Write-Note "Could not preload $OllamaModel ($($_.Exception.Message)); the first audit loads it."
            }
        } else {
            Write-Note "Model $OllamaModel is missing: run 'ollama pull $OllamaModel'. Until then the agent uses fixed rules."
        }
    } else {
        Write-Note 'Ollama is not running (install it from https://ollama.com). The agent will use fixed rules.'
    }
}

function Start-Nodes($nodes) {
    foreach ($n in $nodes) {
        & cmd.exe /c "`"$Root\start-node.bat`" $($n.Id)"
        if ($LASTEXITCODE -ne 0) { Stop-WithError "Could not start $($n.Name)." }
    }
}

function Wait-Nodes($nodes, $timeoutSec) {
    $deadline = (Get-Date).AddSeconds($timeoutSec)
    $pending = @($nodes)
    while ($pending.Count -gt 0 -and (Get-Date) -lt $deadline) {
        Start-Sleep -Seconds 3
        $pending = @($pending | Where-Object { -not (Test-Port '127.0.0.1' $_.Port 500) })
        Write-Host ("  waiting for {0} node(s)..." -f $pending.Count)
    }
    if ($pending.Count -gt 0) {
        Write-Note ("Still not up: " + (($pending | ForEach-Object { $_.Name }) -join ', ') + '. Check their windows / logs\.')
    } else {
        Write-Ok 'all nodes on this laptop are up'
    }
}

function Show-Cluster($cfg) {
    Write-Step "Cluster status ($($cfg['DEVICES']) laptops)"
    $rows = @()
    $roles = @('B', 'A')
    if ($cfg['DEVICES'] -eq '3') { $roles += 'C' }
    foreach ($r in $roles) {
        $ip = $cfg["DEVICE_${r}_IP"]
        $items = @()
        if ($r -eq 'B') { $items += $InfraB }
        $items += Get-RoleNodes $cfg $r
        foreach ($item in $items) {
            $up = Test-Port $ip $item.Port 1200
            $rows += [pscustomobject]@{ Device = "$r ($ip)"; Port = $item.Port; Service = $item.Name; Status = $(if ($up) { 'UP' } else { 'DOWN' }) }
        }
    }
    Show-Rows $rows "Are the other laptops started, on the same network, and were the firewall prompts accepted?"
}

function Show-Rows($rows, $hint) {
    foreach ($row in $rows) {
        $color = if ($row.Status -eq 'UP') { 'Green' } else { 'Red' }
        Write-Host ("  {0,-20} :{1,-6} {2,-24} {3}" -f $row.Device, $row.Port, $row.Service, $row.Status) -ForegroundColor $color
    }
    $down = @($rows | Where-Object { $_.Status -eq 'DOWN' }).Count
    Write-Host ''
    if ($down -eq 0) {
        Write-Host '  All 13 nodes are reachable.' -ForegroundColor Green
    } else {
        Write-Note "$down service(s) unreachable. $hint"
    }
}

function Show-Solo {
    Write-Step 'Cluster status (solo, this laptop)'
    $rows = @()
    $items = @($InfraB) + @(@{ Port = 5432; Name = 'PostgreSQL' }) + @($SoloOrder | ForEach-Object { $AllNodes[$_] })
    foreach ($item in $items) {
        $up = Test-Port '127.0.0.1' $item.Port 800
        $rows += [pscustomobject]@{ Device = 'solo (localhost)'; Port = $item.Port; Service = $item.Name; Status = $(if ($up) { 'UP' } else { 'DOWN' }) }
    }
    Show-Rows $rows 'Check the node windows and logs\, or run stop.bat and start-solo.bat again.'
}

function Wait-ForPort($ip, $port, $label, $timeoutSec) {
    $deadline = (Get-Date).AddSeconds($timeoutSec)
    while (-not (Test-Port $ip $port 1500)) {
        if ((Get-Date) -gt $deadline) { return $false }
        Write-Host "  waiting for $label at ${ip}:$port ..."
        Start-Sleep -Seconds 5
    }
    return $true
}

# ---------------------------------------------------------------------------------------------
if ($Role -eq 'check') {
    # No devices.env: this laptop runs solo
    if (-not (Test-Path $EnvFile)) { Show-Solo; exit 0 }
    $cfg = Get-DeviceConfig 'check'
    Show-Cluster $cfg
    exit 0
}

if ($Role -eq 'solo') {
    $myNodes = @($SoloOrder | ForEach-Object { $AllNodes[$_] })
    Write-Host ''
    Write-Host 'AegisExchange - SOLO: the whole 13-node cluster on this laptop (Docker + 12 Java nodes + Ollama)' -ForegroundColor Cyan

    Write-Step 'Checks'
    Assert-Jars $myNodes
    Assert-PortsFree $myNodes
    Clear-NodeEnvironment

    Write-Step 'Local AI (Ollama)'
    Test-Ollama

    Write-Step 'Infrastructure (Docker): Redpanda, PostgreSQL, Nginx gateway'
    Start-Infrastructure 'localhost' './nginx/nginx.conf'

    Write-Step 'Starting all 12 Java nodes (each in its own window, logs also in logs\)'
    Start-Nodes $myNodes
    Wait-Nodes $myNodes 300
    Show-Solo

    $dashboard = 'http://localhost:8092'
    Write-Host ''
    Write-Host "  Dashboard: $dashboard   sign in as officer / officer-pass  or  trader-1 / trader-pass" -ForegroundColor Cyan
    Write-Host '  Gateway http://localhost:8080 | MCP http://localhost:8090/mcp | Swagger http://localhost:8081/swagger-ui.html'
    Write-Host '  Crash a node: kill-node.bat node-3a   Bring it back: start-node.bat node-3a   Stop all: stop.bat'
    if (-not $NoBrowser) { Start-Process $dashboard }
    exit 0
}

Write-Step 'Network'
$cfg = Get-DeviceConfig $Role
$ipA = $cfg['DEVICE_A_IP']
$ipB = $cfg['DEVICE_B_IP']
$myNodes = Get-RoleNodes $cfg $Role
Write-Host ''
Write-Host ("AegisExchange - Device $Role runs: " + (($myNodes | ForEach-Object { $_.Id }) -join ', ') +
            $(if ($Role -eq 'B') { ' + Docker (Redpanda, PostgreSQL, gateway)' } elseif ($Role -eq 'A') { ' + Ollama' } else { '' })) -ForegroundColor Cyan

Write-Step 'Checks'
Assert-Jars $myNodes
Assert-PortsFree $myNodes
if ($SkipFirewall) { Write-Note 'firewall rule skipped (-SkipFirewall)' } else { Set-FirewallRule $Role }

if ($Role -eq 'B') {
    Write-Step 'Infrastructure (Docker): Redpanda, PostgreSQL, Nginx gateway'
    $host1b = $cfg["DEVICE_$(Get-NodeDevice $cfg 'node-1b')_IP"]
    (Get-Content $NginxTemplate -Raw -ErrorAction Stop).Replace('{{DEVICE_A_IP}}', $ipA).Replace('{{NODE_1B_IP}}', $host1b) |
        Set-Content -Path $NginxGenerated -Encoding ASCII -NoNewline -ErrorAction Stop
    Write-Ok "gateway routes surveillance and governance to Device A ($ipA), Node-1B to $host1b"
    Start-Infrastructure $ipB './nginx/nginx.2devices.conf'

    Write-Step 'Starting Device B nodes'
    Set-NodeEnvironment $cfg 'B'
    Start-Nodes $myNodes
    Wait-Nodes $myNodes 240
    Write-Note "Now run start-device-A.bat on the GPU laptop$(if ($cfg['DEVICES'] -eq '3') { ' and start-device-C.bat on the third laptop' }) (they wait for this one)."
} else {
    if ($Role -eq 'A') {
        Write-Step 'Local AI (Ollama)'
        Test-Ollama
    }

    Write-Step "Waiting for Device B ($ipB)"
    if (-not (Wait-ForPort $ipB 19092 'Redpanda on Device B' 300)) {
        Stop-WithError ("Device B's Redpanda at ${ipB}:19092 is not reachable. Start start-device-B.bat there first, " +
                        'check the laptops are on the same network, and that Device B accepted the firewall prompt.')
    }
    Write-Ok "Device B's event bus is reachable at ${ipB}:19092"
    if (-not (Wait-ForPort $ipB 8083 'Node-2 (sign-in) on Device B' 240)) {
        Write-Note "Node-2 on Device B is not up yet: the nodes here sign in as soon as it is."
    } else {
        Write-Ok "Device B's sign-in service (Node-2) is reachable at ${ipB}:8083"
    }

    Write-Step "Starting Device $Role nodes"
    Set-NodeEnvironment $cfg $Role
    Start-Nodes $myNodes
    Wait-Nodes $myNodes 240
}

Show-Cluster $cfg
$dashboardIp = $cfg["DEVICE_$(Get-NodeDevice $cfg 'node-9')_IP"]
$dashboard = "http://${dashboardIp}:8092"
Write-Host ''
Write-Host "  Dashboard (from any laptop): $dashboard   sign in as officer / officer-pass" -ForegroundColor Cyan
Write-Host '  Stop this laptop: stop.bat      Status of all laptops: check-cluster.bat'
if (-not $NoBrowser) { Start-Process $dashboard }
exit 0
