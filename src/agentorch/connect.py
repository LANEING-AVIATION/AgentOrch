"""Reusable, read-only protocol probes driven by route parameters.

This module never reads the DS deployment or exposes credential values.
Callers resolve private credential references before constructing a ProbeSpec.
"""

from __future__ import annotations

from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from pathlib import Path
import base64
import socket
import subprocess
import urllib.error
import urllib.request


@dataclass(frozen=True)
class ProbeSpec:
    id: str
    protocol: str
    endpoint: str
    port: int
    username: str | None = None
    identity_file: Path | None = None
    host_key_alias: str | None = None
    expected_hostname: str | None = None
    proxy_command: str | None = None
    identity_only: bool = False
    timeout: float = 4
    password: str | None = None
    pinned_host_keys: tuple[tuple[str, str], ...] = ()


@dataclass(frozen=True)
class ProbeResult:
    id: str
    state: str
    level: str
    reason: str


def probe_source_bound_tcp(path: dict, access: ProbeSpec) -> ProbeResult:
    """Probe a TCP path on its source machine without installing target credentials there."""
    path_id = path['id']
    source_ip = path['source_address']
    source_interface = path['source_interface'].replace("'", "''")
    target_ip = path['endpoint']
    target_port = int(path['port'])
    # These values become PowerShell literals; reject anything but literal IPs.
    import ipaddress
    try:
        ipaddress.ip_address(source_ip)
        ipaddress.ip_address(target_ip)
        if not 1 <= target_port <= 65535:
            raise ValueError('port')
    except ValueError:
        return ProbeResult(path_id, 'unknown', 'none', 'invalid_path')
    if not access.identity_file or not access.username:
        return ProbeResult(path_id, 'unknown', 'none', 'missing_source_access')
    script = ("$ProgressPreference='SilentlyContinue'; "
              f"$source=(Get-NetIPAddress -InterfaceAlias '{source_interface}' "
              "-AddressFamily IPv4 -ErrorAction SilentlyContinue | "
              "Where-Object {$_.AddressState -eq 'Preferred'} | Select-Object -First 1).IPAddress; "
              "if(-not $source){'AGENTORCH_NO_SOURCE'; exit}; "
              "try {$c=New-Object Net.Sockets.TcpClient([Net.IPEndPoint]::new("
              "[Net.IPAddress]::Parse($source),0)); "
              f"$a=$c.BeginConnect('{target_ip}',{target_port},$null,$null); "
              "if($a.AsyncWaitHandle.WaitOne(3000)){$c.EndConnect($a); 'AGENTORCH_OK'} "
              "else {'AGENTORCH_TIMEOUT'}; $c.Close()}catch{'AGENTORCH_FAIL'}")
    encoded = base64.b64encode(script.encode('utf-16le')).decode()
    command = ['ssh', '-F', '/dev/null', '-p', str(access.port),
               '-i', str(access.identity_file), '-o', 'IdentitiesOnly=yes',
               '-o', 'BatchMode=yes', '-o', 'StrictHostKeyChecking=yes',
               '-o', 'ConnectTimeout=3', '-o', 'ConnectionAttempts=1']
    if access.host_key_alias:
        command += ['-o', 'HostKeyAlias='+access.host_key_alias]
    command += [f'{access.username}@{access.endpoint}',
                'powershell -NoProfile -EncodedCommand '+encoded]
    try:
        result = subprocess.run(command, capture_output=True, timeout=9, check=False)
    except (OSError, subprocess.TimeoutExpired):
        return ProbeResult(path_id, 'unknown', 'source', 'source_unavailable')
    if result.returncode:
        return ProbeResult(path_id, 'unknown', 'source', 'source_access_failed')
    return ProbeResult(path_id, 'online' if b'AGENTORCH_OK' in result.stdout else 'offline',
                       'tcp', 'source_bound_connect')


def probe(spec: ProbeSpec) -> ProbeResult:
    """Check one route, distinguishing a socket from authenticated identity."""
    if not spec.endpoint or not 1 <= spec.port <= 65535:
        return ProbeResult(spec.id, "unknown", "none", "invalid_endpoint")
    try:
        if spec.protocol == "ssh":
            if not spec.username or not (spec.identity_file or spec.identity_only or spec.password):
                return ProbeResult(spec.id, "unknown", "none", "missing_credential")
            if spec.password:
                if not spec.pinned_host_keys:
                    return ProbeResult(spec.id, 'unknown', 'none', 'missing_host_key_pin')
                import paramiko
                transport = None
                try:
                    transport = paramiko.Transport(socket.create_connection(
                        (spec.endpoint,spec.port),timeout=spec.timeout))
                    transport.start_client(timeout=spec.timeout)
                    key = transport.get_remote_server_key()
                    if (key.get_name(),key.get_base64()) not in spec.pinned_host_keys:
                        return ProbeResult(spec.id,'offline','identity','host_key_mismatch')
                    transport.auth_password(spec.username,spec.password,fallback=False)
                    if not transport.is_authenticated():
                        return ProbeResult(spec.id,'offline','authentication','ssh_failed')
                    channel=transport.open_session(timeout=spec.timeout)
                    channel.settimeout(spec.timeout)
                    channel.exec_command('hostname')
                    output=bytearray()
                    while True:
                        chunk=channel.recv(1024)
                        if not chunk:break
                        output.extend(chunk)
                        if len(output)>4096:break
                    if channel.recv_exit_status()!=0:
                        return ProbeResult(spec.id,'offline','authentication','command_failed')
                    actual=output.decode(errors='replace').strip()
                    if spec.expected_hostname and actual.casefold()!=spec.expected_hostname.casefold():
                        return ProbeResult(spec.id,'offline','identity','host_mismatch')
                    return ProbeResult(spec.id,'online','identity','verified')
                except (OSError, paramiko.SSHException, ValueError, TimeoutError):
                    return ProbeResult(spec.id,'offline','authentication','ssh_failed')
                finally:
                    if transport:transport.close()
            command = ["ssh", "-F", "/dev/null", "-p", str(spec.port),
                       "-o", "IdentitiesOnly=yes",
                       "-o", "BatchMode=yes", "-o", "StrictHostKeyChecking=yes",
                       "-o", f"ConnectTimeout={max(1, int(spec.timeout))}",
                       "-o", "ConnectionAttempts=1"]
            if spec.identity_file:
                command += ["-i", str(spec.identity_file)]
            if spec.identity_only:
                command += ["-o", "PreferredAuthentications=none"]
            if spec.host_key_alias:
                command += ["-o", "HostKeyAlias=" + spec.host_key_alias]
            if spec.proxy_command:
                command += ["-o", "ProxyCommand=" + spec.proxy_command]
            command += [f"{spec.username}@{spec.endpoint}", "hostname"]
            completed = subprocess.run(command, capture_output=True,
                                       timeout=spec.timeout + 4, check=False)
            if completed.returncode:
                if spec.identity_only and b"Permission denied" in completed.stderr:
                    return ProbeResult(spec.id, "online", "ssh_banner", "authentication_refused")
                return ProbeResult(spec.id, "offline", "authentication", "ssh_failed")
            actual = completed.stdout.decode(errors="replace").strip()
            if spec.expected_hostname and actual.casefold() != spec.expected_hostname.casefold():
                return ProbeResult(spec.id, "offline", "identity", "host_mismatch")
            return ProbeResult(spec.id, "online", "identity", "verified")
        if spec.protocol == "winrm":
            opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
            try:
                opener.open(f"http://{spec.endpoint}:{spec.port}/wsman", timeout=spec.timeout)
                return ProbeResult(spec.id, "online", "service", "wsman_response")
            except urllib.error.HTTPError as error:
                if error.code in (401, 405):
                    return ProbeResult(spec.id, "online", "service", "wsman_challenge")
                return ProbeResult(spec.id, "offline", "service", "http_error")
        if spec.protocol in {"tcp", "rdp", "vnc", "frp", "smb"}:
            with socket.create_connection((spec.endpoint, spec.port), spec.timeout):
                return ProbeResult(spec.id, "online", "tcp", "socket_open")
        return ProbeResult(spec.id, "unknown", "none", "unsupported_protocol")
    except (OSError, subprocess.TimeoutExpired, ValueError):
        return ProbeResult(spec.id, "offline", "transport", "connection_failed")


def probe_all(specs: list[ProbeSpec], workers: int = 12) -> dict[str, ProbeResult]:
    """Probe every supplied route independently; one failure cannot hide others."""
    with ThreadPoolExecutor(max_workers=max(1, workers)) as pool:
        results = list(pool.map(probe, specs))
    return {result.id: result for result in results}
