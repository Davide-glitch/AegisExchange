<#
.SYNOPSIS
  AegisExchange 2-laptop setup.

  Device A = laptop with the GPU: Ollama + AI & SecOps plane (Node-5, 6, 7, 8) + Node-1B + Node-3C
  Device B = core hub: Docker (Redpanda, PostgreSQL, Nginx gateway) + Node-1A, 2, 3A, 3B, 4, 9

  Start Device B first, then Device A. Use -Role check on either laptop to see the whole cluster.
  Called by start-device-A.bat, start-device-B.bat and check-cluster.bat.

.PARAMETER Role         A, B or check
.PARAMETER Reconfigure  ask for both IP addresses again
.PARAMETER NoBrowser    do not open the dashboard at the end
.PARAMETER SkipFirewall do not create the inbound firewall rule (e.g. rehearsing both roles on one laptop)
#>
param(
    [Parameter(Mandatory = $true)][ValidateSet('A', 'B', 'check')][string]$Role,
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
$NginxTemplate = Join-Path $Root 'nginx\nginx.2devices.template.conf'
$NginxGenerated = Join-Path $Root 'nginx\nginx.2devices.conf'
$OllamaModel = 'qwen3:8b'

# Which nodes each laptop runs: start-node.bat id, port, name, module (for the jar check)
$Nodes = @{
    'A' = @(
        @{ Id = 'node-5';  Port = 8088; Name = 'Node-5  Surveillance';  Module = 'surveillance-risk-service' },
        @{ Id = 'node-6';  Port = 8089; Name = 'Node-6  Governance';    Module = 'enforcement-governance-service' },
        @{ Id = 'node-7';  Port = 8090; Name = 'Node-7  MCP server';    Module = 'aegis-mcp-server' },
        @{ Id = 'node-8';  Port = 8091; Name = 'Node-8  SecOps agent';  Module = 'autonomous-secops-agent' },
        @{ Id = 'node-1b'; Port = 8082; Name = 'Node-1B Ingestion';     Module = 'order-ingestion-service' },
        @{ Id = 'node-3c'; Port = 8086; Name = 'Node-3C Matching';      Module = 'matching-engine-service' }
    )
    'B' = @(
        @{ Id = 'node-2';  Port = 8083; Name = 'Node-2  Wallet SSOT';   Module = 'account-wallet-service' },
        @{ Id = 'node-1a'; Port = 8081; Name = 'Node-1A Ingestion';     Module = 'order-ingestion-service' },
        @{ Id = 'node-3a'; Port = 8084; Name = 'Node-3A Matching';      Module = 'matching-engine-service' },
        @{ Id = 'node-3b'; Port = 8085; Name = 'Node-3B Matching';      Module = 'matching-engine-service' },
        @{ Id = 'node-4';  Port = 8087; Name = 'Node-4  Market data';   Module = 'market-data-service' },
        @{ Id = 'node-9';  Port = 8092; Name = 'Node-9  Dashboard';     Module = 'aegis-client-suite' }
    )
}
# Docker infrastructure on Device B (PostgreSQL stays local to B, so it is not exposed)
$InfraB = @(
    @{ Port = 19092; Name = 'Redpanda (Kafka)' },
    @{ Port = 8080;  Name = 'Node-0  Nginx gateway' }
)
# Inbound ports each laptop must accept from the other one (also used by check-cluster)
$FirewallPorts = @{
    'A' = @(8082, 8086, 8088, 8089, 8090, 8091)
    'B' = @(8080, 8081, 8083, 8084, 8085, 8087, 8092, 19092)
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
        '# AegisExchange 2-laptop setup. Both laptops must have the same two lines.',
        '# Find an IP with "ipconfig" (Wireless LAN adapter Wi-Fi, IPv4 Address).',
        "DEVICE_A_IP=$($cfg['DEVICE_A_IP'])",
        "DEVICE_B_IP=$($cfg['DEVICE_B_IP'])"
    )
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

function Get-DeviceConfig($myRole) {
    $cfg = Read-DevicesEnv
    $lanIp = Get-LanIp
    $localIps = @(Get-LocalIps)
    $changed = $false

    if ($myRole -in @('A', 'B')) {
        $myKey = "DEVICE_${myRole}_IP"
        $otherRole = if ($myRole -eq 'A') { 'B' } else { 'A' }
        $otherKey = "DEVICE_${otherRole}_IP"

        if ($Reconfigure -or -not (Test-IpText $cfg[$myKey])) {
            Write-Host "This laptop is Device $myRole."
            $cfg[$myKey] = Read-Ip "  IP address of THIS laptop" $lanIp
            $changed = $true
        } elseif ($localIps -notcontains $cfg[$myKey]) {
            Write-Note "devices.env says this laptop is $($cfg[$myKey]), but it now has $lanIp (new network?)."
            $cfg[$myKey] = Read-Ip "  IP address of THIS laptop" $lanIp
            $changed = $true
        }
        if ($Reconfigure -or -not (Test-IpText $cfg[$otherKey])) {
            $label = if ($otherRole -eq 'A') { "Device A (the GPU laptop running the AI)" } else { "Device B (the laptop running Docker)" }
            Write-Host "Run ipconfig on the other laptop and enter its IPv4 address."
            $cfg[$otherKey] = Read-Ip "  IP address of $label" $null
            $changed = $true
        }
    } else {
        foreach ($k in @('DEVICE_A_IP', 'DEVICE_B_IP')) {
            if ($Reconfigure -or -not (Test-IpText $cfg[$k])) {
                $cfg[$k] = Read-Ip "  $k" $null
                $changed = $true
            }
        }
    }
    if ($changed) {
        Save-DevicesEnv $cfg
        Write-Note "Saved to devices.env. The other laptop's devices.env must contain the same two addresses."
    }
    Write-Ok "Device A (AI & SecOps) = $($cfg['DEVICE_A_IP'])    Device B (core hub) = $($cfg['DEVICE_B_IP'])"
    return $cfg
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
    Write-Note "Opening inbound ports $($ports -join ', ') for the other laptop (local network only). Windows asks for admin rights once."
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
        Write-Note "No firewall rule: the other laptop may not reach this one. Re-run and accept the admin prompt."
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
    Write-Step 'Cluster status (both laptops)'
    $rows = @()
    foreach ($role in @('B', 'A')) {
        $ip = $cfg["DEVICE_${role}_IP"]
        $items = @()
        if ($role -eq 'B') { $items += $InfraB }
        $items += $Nodes[$role]
        foreach ($item in $items) {
            $up = Test-Port $ip $item.Port 1200
            $rows += [pscustomobject]@{ Device = "$role ($ip)"; Port = $item.Port; Service = $item.Name; Status = $(if ($up) { 'UP' } else { 'DOWN' }) }
        }
    }
    foreach ($r in $rows) {
        $color = if ($r.Status -eq 'UP') { 'Green' } else { 'Red' }
        Write-Host ("  {0,-20} :{1,-6} {2,-24} {3}" -f $r.Device, $r.Port, $r.Service, $r.Status) -ForegroundColor $color
    }
    $down = @($rows | Where-Object { $_.Status -eq 'DOWN' }).Count
    if ($down -eq 0) {
        Write-Host ''
        Write-Host '  All 13 nodes are reachable.' -ForegroundColor Green
    } else {
        Write-Host ''
        Write-Note "$down service(s) unreachable. Is the other laptop started, on the same network, and were the firewall prompts accepted?"
    }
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
    $cfg = Get-DeviceConfig 'check'
    Show-Cluster $cfg
    exit 0
}

Write-Host ''
if ($Role -eq 'A') {
    Write-Host 'AegisExchange - Device A: AI & SecOps (Ollama, Node-5/6/7/8) + Node-1B + Node-3C' -ForegroundColor Cyan
} else {
    Write-Host 'AegisExchange - Device B: core hub (Docker: Redpanda, PostgreSQL, gateway) + Node-1A/2/3A/3B/4/9' -ForegroundColor Cyan
}

Write-Step 'Network'
$cfg = Get-DeviceConfig $Role
$ipA = $cfg['DEVICE_A_IP']
$ipB = $cfg['DEVICE_B_IP']

Write-Step 'Checks'
Assert-Jars $Nodes[$Role]
Assert-PortsFree $Nodes[$Role]
if ($SkipFirewall) { Write-Note 'firewall rule skipped (-SkipFirewall)' } else { Set-FirewallRule $Role }

if ($Role -eq 'B') {
    & docker info *> $null
    if ($LASTEXITCODE -ne 0) { Stop-WithError 'Docker is not running. Start Docker Desktop and run this again.' }
    Write-Ok 'Docker is running'

    Write-Step 'Infrastructure (Docker): Redpanda, PostgreSQL, Nginx gateway'
    (Get-Content $NginxTemplate -Raw -ErrorAction Stop).Replace('{{DEVICE_A_IP}}', $ipA) |
        Set-Content -Path $NginxGenerated -Encoding ASCII -NoNewline -ErrorAction Stop
    Write-Ok "gateway routes surveillance, governance and Node-1B to Device A ($ipA)"
    $env:NGINX_CONF = './nginx/nginx.2devices.conf'
    $env:KAFKA_ADVERTISED_HOST = $ipB
    # Start from a clean exchange (fresh topics and database), like start.bat after stop.bat.
    # This also makes Redpanda advertise the current IP and nginx load the current config.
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
    Write-Ok "Redpanda topics ready, advertised to the network as ${ipB}:19092"

    Write-Step 'Starting Device B nodes'
    $env:KAFKA_SERVERS = 'localhost:19092'
    $env:GATEWAY_URL = 'http://localhost:8080'
    $env:AGENT_URL = "http://${ipA}:8091"
    Start-Nodes $Nodes['B']
    Wait-Nodes $Nodes['B'] 240
    Write-Note 'Now run start-device-A.bat on the GPU laptop (it waits for this one).'
} else {
    Write-Step 'Local AI (Ollama)'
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
        } else {
            Write-Note "Model $OllamaModel is missing: run 'ollama pull $OllamaModel'. Until then the agent uses fixed rules."
        }
    } else {
        Write-Note 'Ollama is not running (install it from https://ollama.com). The agent will use fixed rules.'
    }

    Write-Step "Waiting for Device B ($ipB)"
    if (-not (Wait-ForPort $ipB 19092 'Redpanda on Device B' 300)) {
        Stop-WithError ("Device B's Redpanda at ${ipB}:19092 is not reachable. Start start-device-B.bat there first, " +
                        'check both laptops are on the same network, and that Device B accepted the firewall prompt.')
    }
    Write-Ok "Device B's event bus is reachable at ${ipB}:19092"

    Write-Step 'Starting Device A nodes'
    $env:KAFKA_SERVERS = "${ipB}:19092"
    Start-Nodes $Nodes['A']
    Wait-Nodes $Nodes['A'] 240
}

Show-Cluster $cfg
$dashboard = "http://${ipB}:8092"
Write-Host ''
Write-Host "  Dashboard (from either laptop): $dashboard" -ForegroundColor Cyan
Write-Host '  Stop this laptop: stop.bat      Status of both laptops: check-cluster.bat'
if (-not $NoBrowser) { Start-Process $dashboard }
exit 0
