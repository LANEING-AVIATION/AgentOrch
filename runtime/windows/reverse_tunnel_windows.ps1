param([Parameter(Mandatory=$true)][string]$Profile)
$ErrorActionPreference = 'Stop'
$cfg = Get-Content -LiteralPath $Profile -Raw | ConvertFrom-Json
foreach ($field in @('engine','executable','host','user','identity_file','forwards')) {
    if (-not $cfg.$field) { throw ('Missing ' + $field) }
}
if ($cfg.engine -notin @('openssh','plink')) { throw 'Unsupported tunnel engine' }
$forwardSpecs = @()
foreach ($forward in $cfg.forwards) {
    if ($forward -is [string]) {
        $direction = 'remote'; $value = $forward
    } else {
        $direction = [string]$forward.direction
        if (-not $direction) { $direction = 'remote' }
        $listen = $forward.listen_port
        if (-not $listen) { $listen = $forward.remote_port }
        $value = ('{0}:{1}:{2}:{3}' -f $forward.bind,$listen,$forward.target_host,$forward.target_port)
    }
    if ($direction -notin @('local','remote') -or
        $value -notmatch '^127\.0\.0\.1:\d+:[^:]+:\d+$') {
        throw 'Invalid or non-loopback forward'
    }
    $forwardSpecs += [pscustomobject]@{direction=$direction;value=$value}
}
if ($cfg.engine -eq 'plink' -and $cfg.source_interfaces) {
    throw 'Plink adapter does not support source-interface selection'
}
$mutexName = 'Global\AgentOrchRelay-' + ([IO.Path]::GetFileNameWithoutExtension($Profile) -replace '[^a-zA-Z0-9_-]','_')
$mutex = New-Object Threading.Mutex($false,$mutexName)
if (-not $mutex.WaitOne(0)) { exit 0 }
$log = Join-Path (Split-Path -Parent $Profile) 'agentorch-runtime.log'
function Note([string]$message) {
    Add-Content -LiteralPath $log -Value ((Get-Date -Format 's') + ' ' + $message)
}
function SourceAddress {
    foreach ($alias in $cfg.source_interfaces) {
        $addresses = Get-NetIPAddress -InterfaceAlias $alias -AddressFamily IPv4 -ErrorAction SilentlyContinue |
            Where-Object { $_.AddressState -eq 'Preferred' }
        foreach ($address in $addresses) {
            $client = $null
            try {
                $client = New-Object Net.Sockets.TcpClient(
                    [Net.IPEndPoint]::new([Net.IPAddress]::Parse($address.IPAddress),0))
                $pending = $client.BeginConnect($cfg.host,[int]$cfg.port,$null,$null)
                if ($pending.AsyncWaitHandle.WaitOne(3000)) {
                    $client.EndConnect($pending)
                    return $address.IPAddress
                }
            } catch { }
            finally { if ($client) { $client.Close() } }
        }
    }
    return $null
}
function TunnelArguments([string]$source) {
    if ($cfg.engine -eq 'openssh') {
        $args = @('-N','-T','-F','NUL','-i',$cfg.identity_file,'-p',([string]$cfg.port),
            '-o','IdentitiesOnly=yes','-o','BatchMode=yes','-o','StrictHostKeyChecking=yes',
            '-o',('UserKnownHostsFile=' + $cfg.known_hosts_file),
            '-o','ExitOnForwardFailure=yes',
            '-o',('ServerAliveInterval=' + $(if ($cfg.alive_interval) {$cfg.alive_interval} else {30})),
            '-o',('ServerAliveCountMax=' + $(if ($cfg.alive_failures) {$cfg.alive_failures} else {3})))
        if ($source) { $args += @('-b',$source) }
        foreach ($forward in $forwardSpecs) {
            $args += @($(if ($forward.direction -eq 'local') {'-L'} else {'-R'}),$forward.value)
        }
        $args += ($cfg.user + '@' + $cfg.host)
        return ,$args
    }
    $args = @('-ssh','-batch','-noagent','-N','-T','-P',([string]$cfg.port),
        '-i',$cfg.identity_file,'-hostkey',$cfg.host_key_fingerprint)
    foreach ($forward in $forwardSpecs) {
        $args += @($(if ($forward.direction -eq 'local') {'-L'} else {'-R'}),$forward.value)
    }
    $args += ($cfg.user + '@' + $cfg.host)
    return ,$args
}
try {
    while ($true) {
        $source = $null
        if ($cfg.source_interfaces -and $cfg.source_interfaces.Count) {
            $source = SourceAddress
            if (-not $source) { Note 'No configured source interface reaches relay'; Start-Sleep -Seconds 10; continue }
        }
        $arguments = TunnelArguments $source
        Note ('Starting ' + $cfg.engine + ' source=' + $source)
        try {
            $child = Start-Process -FilePath $cfg.executable -ArgumentList $arguments -PassThru -WindowStyle Hidden
            $changes = 0
            while (-not $child.HasExited) {
                Start-Sleep -Seconds 10
                $child.Refresh()
                if ($cfg.source_interfaces -and $cfg.source_interfaces.Count) {
                    $preferred = SourceAddress
                    if ($preferred -ne $source) { $changes++ } else { $changes = 0 }
                    if ($changes -ge 2) {
                        Note ('Source changed ' + $source + ' -> ' + $preferred)
                        Stop-Process -Id $child.Id -Force -ErrorAction SilentlyContinue
                        break
                    }
                }
            }
            $child.WaitForExit()
            Note ('Tunnel exited code=' + $child.ExitCode)
        } catch { Note ('Tunnel start failed: ' + $_.Exception.GetType().Name) }
        Start-Sleep -Seconds 3
    }
} finally { $mutex.ReleaseMutex(); $mutex.Dispose() }
