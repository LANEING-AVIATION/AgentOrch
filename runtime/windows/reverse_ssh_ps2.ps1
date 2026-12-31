param([Parameter(Mandatory=$true)][string]$Profile,[switch]$Check)
$ErrorActionPreference = 'Stop'
$cfg = @{}
$forwards = @()
$interfaces = @()
foreach ($line in (Get-Content -LiteralPath $Profile)) {
    if ($line -match '^([^#=]+)=(.*)$') {
        $key = $matches[1].Trim(); $value = $matches[2].Trim()
        if ($key -eq 'forward') { $forwards += $value }
        elseif ($key -eq 'source_interface') { $interfaces += $value }
        else { $cfg[$key] = $value }
    }
}
if (-not $cfg.engine) { $cfg.engine = 'openssh' }
if (-not $cfg.executable) { $cfg.executable = $cfg.ssh }
if (-not $cfg.port) { $cfg.port = '22' }
if (-not $cfg.alive_interval) { $cfg.alive_interval = '30' }
if (-not $cfg.alive_failures) { $cfg.alive_failures = '3' }
foreach ($name in @('executable','host','user','identity_file')) {
    if (-not $cfg[$name]) { throw ('Missing ' + $name) }
}
if ($cfg.engine -eq 'openssh') {
    if (-not $cfg.known_hosts_file) { throw 'Missing known_hosts_file' }
} elseif ($cfg.engine -eq 'plink') {
    if (-not $cfg.host_key_fingerprint) { throw 'Missing host_key_fingerprint' }
    if ($interfaces.Count) { throw 'Plink cannot bind a source interface' }
} else { throw 'Unsupported engine' }
if ($forwards.Count -eq 0 -and $cfg.forwards) {
    foreach ($forward in ($cfg.forwards -split ';')) {
        $direction = 'R'; if ($cfg.forward_type -eq 'local') { $direction = 'L' }
        $forwards += ($direction + '|' + $forward)
    }
}
if ($forwards.Count -eq 0) { throw 'Missing forwards' }
foreach ($spec in $forwards) {
    $parts = $spec -split '\|',2
    if ($parts.Count -ne 2 -or ($parts[0] -ne 'L' -and $parts[0] -ne 'R') -or
        $parts[1] -notmatch '^127\.0\.0\.1:\d+:[^:]+:\d+$') {
        throw 'Invalid or non-loopback forward'
    }
}
if ($Check) { Write-Output 'valid'; return }

$mutexName = 'Global\AgentOrchRelay-' + ([IO.Path]::GetFileNameWithoutExtension($Profile) -replace '[^a-zA-Z0-9_-]','_')
$mutex = New-Object Threading.Mutex($false,$mutexName)
if (-not $mutex.WaitOne(0)) { exit 0 }

function NodeInstances([string]$className) {
    if (Get-Command Get-CimInstance -ErrorAction SilentlyContinue) {
        $items = Get-CimInstance -ClassName $className
    } else {
        $items = Get-WmiObject -Class $className
    }
    return $items
}

function SourceAddress {
    foreach ($alias in $interfaces) {
        $adapter = NodeInstances 'Win32_NetworkAdapter' | Where-Object { $_.NetConnectionID -eq $alias } | Select-Object -First 1
        if (-not $adapter) { continue }
        $config = NodeInstances 'Win32_NetworkAdapterConfiguration' | Where-Object { $_.Index -eq $adapter.Index } | Select-Object -First 1
        if (-not $config) { continue }
        foreach ($address in $config.IPAddress) {
            if ($address -notmatch '^\d+\.\d+\.\d+\.\d+$') { continue }
            $client = $null
            try {
                $ip = [Net.IPAddress]::Parse($address)
                $endpoint = New-Object Net.IPEndPoint -ArgumentList @($ip,0)
                $client = New-Object Net.Sockets.TcpClient -ArgumentList @($endpoint)
                $pending = $client.BeginConnect($cfg.host,[int]$cfg.port,$null,$null)
                if ($pending.AsyncWaitHandle.WaitOne(3000)) {
                    $client.EndConnect($pending)
                    return $address
                }
            } catch { }
            finally { if ($client) { $client.Close() } }
        }
    }
    return $null
}

function TunnelArguments([string]$source) {
    if ($cfg.engine -eq 'openssh') {
        $arguments = @('-N','-T','-F','NUL','-i',$cfg.identity_file,'-p',$cfg.port,
            '-o','IdentitiesOnly=yes','-o','BatchMode=yes','-o','StrictHostKeyChecking=yes',
            '-o',('UserKnownHostsFile=' + $cfg.known_hosts_file),
            '-o','ExitOnForwardFailure=yes',
            '-o',('ServerAliveInterval=' + $cfg.alive_interval),
            '-o',('ServerAliveCountMax=' + $cfg.alive_failures))
        if ($cfg.host_key_algorithms) { $arguments += @('-o',('HostKeyAlgorithms=' + $cfg.host_key_algorithms)) }
        if ($source) { $arguments += @('-b',$source) }
    } else {
        $arguments = @('-ssh','-batch','-noagent','-N','-T','-P',$cfg.port,
            '-i',$cfg.identity_file,'-hostkey',$cfg.host_key_fingerprint)
    }
    foreach ($spec in $forwards) {
        $pair = $spec -split '\|',2
        $arguments += @(('-' + $pair[0]),$pair[1])
    }
    $arguments += ($cfg.user + '@' + $cfg.host)
    return ,$arguments
}

function ExistingTunnel {
    $first = ($forwards[0] -split '\|',2)[1]
    $binary = [IO.Path]::GetFileName($cfg.executable)
    $existing = NodeInstances 'Win32_Process' | Where-Object {
        $_.Name -ieq $binary -and
        $_.CommandLine -match [regex]::Escape($cfg.identity_file) -and
        $_.CommandLine -match [regex]::Escape($cfg.host) -and
        $_.CommandLine -match [regex]::Escape($first)
    } | Select-Object -First 1
    return $existing
}

try {
    while ($true) {
        $source = $null
        if ($interfaces.Count) {
            $source = SourceAddress
            if (-not $source) { Start-Sleep -Seconds 10; continue }
        }
        $existing = ExistingTunnel
        if ($existing) {
            $changes = 0
            while (Get-Process -Id $existing.ProcessId -ErrorAction SilentlyContinue) {
                Start-Sleep -Seconds 10
                if ($interfaces.Count) {
                    $preferred = SourceAddress
                    if ($preferred -ne $source) { $changes++ } else { $changes = 0 }
                    if ($changes -ge 2) {
                        Stop-Process -Id $existing.ProcessId -Force -ErrorAction SilentlyContinue
                        break
                    }
                }
            }
            continue
        }
        $start = Get-Date
        try {
            $child = Start-Process -FilePath $cfg.executable -ArgumentList (TunnelArguments $source) -PassThru -WindowStyle Hidden
            $changes = 0
            while (-not $child.HasExited) {
                Start-Sleep -Seconds 10
                $child.Refresh()
                if ($interfaces.Count) {
                    $preferred = SourceAddress
                    if ($preferred -ne $source) { $changes++ } else { $changes = 0 }
                    if ($changes -ge 2) {
                        Stop-Process -Id $child.Id -Force -ErrorAction SilentlyContinue
                        break
                    }
                }
            }
            $child.WaitForExit()
        } catch { }
        if (((Get-Date)-$start).TotalSeconds -lt 60) { Start-Sleep -Seconds 10 }
        else { Start-Sleep -Seconds 2 }
    }
} finally { $mutex.ReleaseMutex(); $mutex.Dispose() }
