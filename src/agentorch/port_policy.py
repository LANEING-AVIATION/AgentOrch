"""Controller-side registry for loopback-only VPS relay listeners."""

from __future__ import annotations


def relay_ports(config: dict) -> set[int]:
    ports: set[int] = set()
    for tunnel in config.get('tunnels', {}).values():
        if tunnel.get('bind_endpoint') not in (None, '127.0.0.1', '::1'):
            raise ValueError('relay listeners must bind to loopback')
        forwards = list(tunnel.get('forwards', []))
        if tunnel.get('ssh_forward'):
            forwards.append(tunnel['ssh_forward'])
        for forward in forwards:
            port = int(forward['remote_port'])
            if not 1 <= port <= 65535 or port in ports:
                raise ValueError('invalid or duplicate relay port')
            ports.add(port)
    return ports


def next_relay_port(config: dict, start: int = 16000, stop: int = 29999,
                    reserved=()) -> int:
    used = relay_ports(config) | {int(port) for port in reserved}
    for port in range(start, stop + 1):
        if port not in used:
            return port
    raise ValueError('relay port pool exhausted')
