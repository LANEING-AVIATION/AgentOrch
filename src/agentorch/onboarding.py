"""Interactive SSH enrollment from the controller or an SSH-reachable source."""

from __future__ import annotations

from contextlib import contextmanager
from getpass import getpass
import hashlib
import ipaddress
import re
import socket

from .lifecycle import reachable_source_paths, resolve_mac
from .rdp import _tunnel
from .tui import Store


MAC_PATTERN = re.compile(r'^(?:[0-9a-f]{2}:){5}[0-9a-f]{2}$')


def _normalize_mac(value: str) -> str | None:
    value = value.strip().lower().replace('-', ':')
    return value if MAC_PATTERN.fullmatch(value) and value != '00:00:00:00:00:00' else None


@contextmanager
def target_socket(path, config: dict, target_ip: str, target_port: int = 22):
    """Public relays only carry bytes; target credentials stay here."""
    if path.route_id is None:
        yield (target_ip, target_port)
        return
    route = next(item for item in config['routes'] if item['id'] == path.route_id)
    tunnel, port = _tunnel({'endpoint': target_ip, 'port': target_port}, route,
                           config['credentials'][route['credential']],
                           config['host_keys'][route['host_key']], config)
    try:
        yield ('127.0.0.1', port)
    finally:
        tunnel.terminate()


def _run(transport, command: str) -> tuple[int, str]:
    channel = transport.open_session(timeout=8)
    channel.settimeout(8)
    channel.exec_command(command)
    chunks = []
    while True:
        data = channel.recv(4096)
        if not data:
            break
        chunks.append(data)
        if sum(map(len, chunks)) > 65536:
            raise ValueError('remote identity response is too large')
    return channel.recv_exit_status(), b''.join(chunks).decode('utf-8', errors='replace').strip()


def _discover(transport) -> tuple[str, str, list[str]]:
    code, output = _run(transport, "uname -s && hostname && ip -o link")
    if code == 0 and output.splitlines()[0].lower() == 'linux':
        lines = output.splitlines()
        macs = list(dict.fromkeys(filter(None, (_normalize_mac(value)
                    for value in re.findall(r'link/ether\s+([0-9a-fA-F:]{17})', output)))))
        if macs:
            return 'linux', lines[1].strip(), macs
    # Windows OpenSSH commonly uses PowerShell as its default shell.
    script = ("$h=$env:COMPUTERNAME; $m=Get-NetAdapter | "
              "Where-Object {$_.MacAddress -and $_.Status -ne 'Disabled'} | "
              "ForEach-Object {$_.MacAddress.Replace('-',':')}; "
              "Write-Output ('AGENTORCH_HOST='+$h); "
              "foreach($x in $m){Write-Output ('AGENTORCH_MAC='+$x)}")
    import base64
    encoded = base64.b64encode(script.encode('utf-16le')).decode()
    code, output = _run(transport, 'powershell -NoProfile -EncodedCommand ' + encoded)
    if code == 0 and 'AGENTORCH_HOST=' in output:
        name = next(line.split('=', 1)[1] for line in output.splitlines()
                    if line.startswith('AGENTORCH_HOST='))
        macs = list(dict.fromkeys(filter(None, (_normalize_mac(line.split('=', 1)[1])
                    for line in output.splitlines() if line.startswith('AGENTORCH_MAC=')))))
        if macs:
            return 'windows', name, macs
    raise ValueError('authenticated host did not return a verifiable Windows/Linux MAC identity')


def _new_id(prefix: str, existing: dict | set) -> str:
    number = 1
    while f'{prefix}_{number}' in existing:
        number += 1
    return f'{prefix}_{number}'


def add(source_mac: str, target_ip: str, store: Store | None = None, *,
        port: int = 22, vm: dict | None = None, network_mode: str = '') -> dict:
    """Enroll an existing SSH target reachable directly from the chosen source."""
    import paramiko

    store = store or Store()
    source = resolve_mac(store.info, source_mac)
    address = ipaddress.ip_address(target_ip)
    if address.is_loopback or address.is_unspecified or address.is_multicast:
        raise ValueError('target IP must be a non-loopback unicast address')
    paths = reachable_source_paths(source, store.config, store.info)
    if not paths:
        raise ValueError('source currently has no authenticated management path from this controller')
    if not 1 <= port <= 65535:
        raise ValueError('invalid SSH port')
    protocol, target_port = 'ssh', port
    username = input('Target login username: ').strip()
    if not username:
        raise ValueError('login username is required')
    password = getpass('Target login password (not echoed): ')
    if not password:
        raise ValueError('password is required for this enrollment adapter')
    errors = []
    known = []
    host_key = None
    for path in paths:
        try:
            with target_socket(path, store.config, str(address), target_port) as endpoint:
                transport = paramiko.Transport(socket.create_connection(endpoint, timeout=6))
                try:
                    transport.start_client(timeout=8)
                    host_key = transport.get_remote_server_key()
                    fingerprint = hashlib.sha256(host_key.asbytes()).hexdigest()
                    known = [(key_id, item) for key_id, item in store.config['host_keys'].items()
                             if any(entry.get('algorithm') == host_key.get_name() and
                                    entry.get('public_key') == host_key.get_base64()
                                    for entry in item.get('keys', []))]
                    if not known:
                        print('Target SSH host-key SHA256:', fingerprint)
                        if input('Confirm this fingerprint from a trusted source [yes/no]: ').strip().lower() != 'yes':
                            raise ValueError('SSH host key was not confirmed')
                    transport.auth_password(username, password, fallback=False)
                    if not transport.is_authenticated():
                        raise ValueError('target SSH login failed')
                    platform, hostname, macs = _discover(transport)
                finally:
                    transport.close()
            break
        except (OSError, TimeoutError, paramiko.SSHException) as error:
            errors.append(type(error).__name__)
    else:
        raise ValueError('no source path authenticated the target: ' + ', '.join(errors))

    matches = {store.info['mac_index'][mac] for mac in macs
               if mac in store.info['mac_index']}
    if len(matches) > 1:
        raise ValueError('target MACs conflict with multiple registered computers')
    target = next(iter(matches), macs[0])
    if target == source:
        raise ValueError('source and target are the same computer')
    if vm:
        existing = store.info['machines'].get(target, {})
        if existing and any(existing.get(k) != v for k, v in vm.items()):
            raise ValueError('existing identity conflicts with VM host or hypervisor')
        if target == vm['parent']:
            raise ValueError('guest identity matches its host')
    if network_mode == 'nat_forward' and not vm:
        raise ValueError('forwarded access requires a VM host')
    element_id = _new_id('element', {item['id'] for item in store.config['elements']})
    credential_id = _new_id('login', store.config['credentials'])
    host_key_id = known[0][0] if known else _new_id('hostkey', store.config['host_keys'])
    route_id = _new_id('manage', {item['id'] for item in store.config['routes']})
    projects = list(store.info.get('projects', {}))
    print(f'Authenticated {hostname} ({platform}); verified MACs: {", ".join(macs)}')
    if input('Save this node and directed SSH element [yes/no]: ').strip().lower() != 'yes':
        return {'saved': False, 'target': target, 'source': source}

    def commit():
        config, info = store.config, store.info
        if target not in info['machines']:
            info['machines'][target] = {
                'name': hostname, 'mnemonic': hostname, 'services': '',
                'platform': platform, 'access_classification': 'private',
                'projects': projects[:1],
                'aliases': [{'type': 'mac', 'value': mac} for mac in macs]}
        else:
            for mac in macs:
                if mac not in [item['value'] for item in info['machines'][target]['aliases']]:
                    info['machines'][target]['aliases'].append({'type': 'mac', 'value': mac})
        if vm:
            info['machines'][target].update(vm)
        config['credentials'][credential_id] = {'method': 'password', 'username': username,
                                                'password': password}
        if not known:
            config['host_keys'][host_key_id] = {
                'alias': str(address),
                'keys': [{'algorithm': host_key.get_name(),
                          'public_key': host_key.get_base64()}]}
        if network_mode != 'nat_forward':
            element = {'id': element_id, 'source_mac': source_mac.lower().replace('-', ':'),
                       'target_ip': str(address), 'target': target,
                       'protocol': protocol, 'port': target_port}
            if network_mode:
                element['network_mode'] = network_mode
            config['elements'].append(element)
        route = {'id': route_id, 'target': target, 'protocol': protocol,
                 'endpoint': str(address), 'port': target_port, 'username': username,
                 'credential': credential_id}
        if network_mode == 'nat_forward':
            route['network_mode'] = network_mode
        if host_key_id:
            route['host_key'] = host_key_id
        if path.route_id:
            route['via'] = [*next(item for item in config['routes']
                                  if item['id'] == path.route_id).get('via', []), source]
            route['probe'] = {'proxy_route': path.route_id,
                              'proxy_endpoint': '%h:%p'}
        config['routes'].append(route)
    store.mutate(commit)
    return {'saved': True, 'source': source, 'target': target,
            'element': None if network_mode == 'nat_forward' else element_id, 'route': route_id}
