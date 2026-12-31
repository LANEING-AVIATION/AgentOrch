"""Topology-aware, credential-safe node onboarding primitives.

This module deliberately separates a dialable socket, authenticated source
access, and a registered management route.  A public relay only forwards TCP;
the controller supplies the target credential at the far end of the stream.
"""

from __future__ import annotations

from dataclasses import dataclass
import ipaddress
from pathlib import Path
import socket
import subprocess
import time

from .connect import ProbeSpec, probe
from .network_path import path_kind


@dataclass(frozen=True)
class SourcePath:
    source: str
    route_id: str | None
    protocol: str
    endpoint: str
    latency_ms: int


def resolve_mac(info: dict, value: str) -> str:
    """Resolve every verified interface MAC to one physical computer."""
    mac = value.strip().lower().replace('-', ':')
    return info.get('mac_index', {}).get(mac) or (
        mac if mac in info.get('machines', {}) else _unknown_mac(mac))


def _unknown_mac(mac: str) -> str:
    raise ValueError(f'unknown source MAC: {mac}')


def controller_mac(info: dict) -> str:
    found = [key for key, node in info['machines'].items()
             if node.get('name') == 'local']
    if len(found) != 1:
        raise ValueError('controller identity is not unique')
    return found[0]


def _spec(route: dict, config: dict) -> ProbeSpec | None:
    """Build an authenticated candidate; identity-only banners are excluded."""
    credential = config.get('credentials', {}).get(route.get('credential'), {})
    settings = route.get('probe', {})
    if settings.get('identity_only') or route.get('protocol') != 'ssh':
        return None
    host_key = config.get('host_keys', {}).get(route.get('host_key'), {})
    key = credential.get('identity_file')
    password = credential.get('password')
    if not key and not password:
        return None
    proxy = None
    if settings.get('proxy_route'):
        jumps = {item['id']: item for item in config['routes']}
        jump = jumps.get(settings['proxy_route'])
        if not jump:
            return None
        jump_key = config.get('credentials', {}).get(jump.get('credential'), {}).get('identity_file')
        if not jump_key:
            return None
        # This is passed as one SSH option; no shell is invoked by AgentOrch.
        # Reject untrusted path data before it can enter OpenSSH's ProxyCommand.
        for value in (jump_key, jump['username'], jump['endpoint'],
                      settings.get('proxy_endpoint', '%h:%p')):
            if any(char.isspace() or char in "'\"`;|&$(){}<>\\" for char in value):
                return None
        proxy = (f"ssh -F /dev/null -i {jump_key} -o IdentitiesOnly=yes "
                 f"-o BatchMode=yes -o StrictHostKeyChecking=yes -p {int(jump['port'])} "
                 f"{jump['username']}@{jump['endpoint']} -W "
                 f"{settings.get('proxy_endpoint', '%h:%p')}")
    return ProbeSpec(route['id'], 'ssh', settings.get('endpoint', route['endpoint']),
                     int(route['port']), route.get('username'), Path(key) if key else None,
                     settings.get('host_key_alias', host_key.get('alias')),
                     settings.get('expected_hostname'), proxy, False, 3, password,
                     tuple((item['algorithm'], item['public_key'])
                           for item in host_key.get('keys', []) if isinstance(item, dict)))


def reachable_source_paths(source: str, config: dict, info: dict) -> list[SourcePath]:
    """Measure currently authenticated controller-to-source routes."""
    if source not in info['machines']:
        raise ValueError('source is not registered')
    if source == controller_mac(info):
        return [SourcePath(source, None, 'local', 'localhost', 0)]
    candidates = []
    for route in config['routes']:
        if route.get('target') != source:
            continue
        spec = _spec(route, config)
        if spec is None:
            continue
        if not route.get('via') and not route.get('probe', {}).get('proxy_route'):
            if path_kind(spec.endpoint, spec.port) == 'overlay':
                continue
        started = time.monotonic()
        result = probe(spec)
        if result.state == 'online' and result.level == 'identity':
            candidates.append(SourcePath(source, route['id'], 'ssh', spec.endpoint,
                                         int((time.monotonic() - started) * 1000)))
    return sorted(candidates, key=lambda item: (bool(item.route_id and
                  next(r for r in config['routes'] if r['id'] == item.route_id).get('probe', {}).get('proxy_route')),
                  item.latency_ms))


def direct_tcp_candidates(target_ip: str, ports: tuple[int, ...] = (22, 5985)) -> list[int]:
    """Controller-side socket check; successful ports still need authentication."""
    address = ipaddress.ip_address(target_ip)
    if address.is_multicast or address.is_unspecified or address.is_loopback:
        raise ValueError('target must be a non-loopback unicast IP')
    found = []
    for port in ports:
        try:
            with socket.create_connection((str(address), port), timeout=2):
                found.append(port)
        except OSError:
            pass
    return found


def ssh_forward_command(route: dict, config: dict, target_ip: str, target_port: int,
                        local_port: int) -> list[str]:
    """Create a controller-owned byte tunnel through an SSH source node."""
    spec = _spec(route, config)
    if spec is None or not spec.identity_file:
        raise ValueError('source lacks a verified key-based SSH management route')
    address = ipaddress.ip_address(target_ip)
    if not 1 <= target_port <= 65535 or not 1 <= local_port <= 65535:
        raise ValueError('invalid forward port')
    command = ['ssh', '-F', '/dev/null', '-N', '-T', '-p', str(spec.port),
               '-i', str(spec.identity_file), '-o', 'IdentitiesOnly=yes',
               '-o', 'BatchMode=yes', '-o', 'StrictHostKeyChecking=yes',
               '-o', 'ExitOnForwardFailure=yes', '-o', 'ConnectTimeout=4']
    if spec.host_key_alias:
        command += ['-o', 'HostKeyAlias=' + spec.host_key_alias]
    if spec.proxy_command:
        command += ['-o', 'ProxyCommand=' + spec.proxy_command]
    command += ['-L', f'127.0.0.1:{local_port}:{address}:{target_port}',
                f'{spec.username}@{spec.endpoint}']
    return command


def source_tcp_candidates(path: SourcePath, config: dict, target_ip: str,
                          ports: tuple[int, ...] = (22, 5985)) -> list[int]:
    """Probe from the selected source, never by assuming controller reachability."""
    ipaddress.ip_address(target_ip)
    if path.protocol == 'local':
        return direct_tcp_candidates(target_ip, ports)
    route = next(r for r in config['routes'] if r['id'] == path.route_id)
    spec = _spec(route, config)
    if spec is None or not spec.identity_file:
        return []
    # OpenSSH's remote -W asks the source SSH server to dial the target.
    # No target credential is present in this process or on the source host.
    found = []
    for port in ports:
        command = ssh_forward_command(route, config, target_ip, port, 1)
        index = command.index('-L')
        command[index:index+2] = ['-W', f'{target_ip}:{port}']
        command.remove('-N')
        try:
            result = subprocess.run(command, input=b'', capture_output=True,
                                    timeout=7, check=False)
        except (OSError, subprocess.TimeoutExpired):
            continue
        # An SSH banner confirms the service at the far end is an SSH server.
        # It is still not an authenticated management path.
        if result.returncode == 0 and (port != 22 or result.stdout.startswith(b'SSH-')):
            found.append(port)
    return found
