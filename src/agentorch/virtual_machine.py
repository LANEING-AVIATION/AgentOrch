"""Guest enrollment through an authenticated host or a guest SSH endpoint."""

import re
import socket

from .lifecycle import _spec, reachable_source_paths, resolve_mac
from .onboarding import _normalize_mac, _run, add
from .tui import numbered

NETWORK_MODES = {
    'bridged': '桥接 / 外部虚拟交换机',
    'dedicated': '独占物理网卡 / PCI 直通',
    'host_only': '仅宿主机 / 内部交换机',
    'isolated': '隔离网络 / 私有交换机',
    'nat': 'NAT 内网地址（从可达内网的节点接入）',
    'nat_forward': 'NAT 端口映射（填写转发入口）',
}


def wsl_command(entry):
    distribution = entry['distribution']
    user = entry['user']
    if not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.-]{0,127}', distribution):
        raise ValueError('Invalid WSL distribution name')
    if not re.fullmatch(r'[A-Za-z_][A-Za-z0-9_.-]*', user):
        raise ValueError('Invalid WSL user')
    return f'wsl.exe --distribution {distribution} --user {user} --exec /bin/bash'


def host_transport(store, parent):
    import paramiko

    for path in reachable_source_paths(parent, store.config, store.info):
        if not path.route_id:
            continue
        route = next(r for r in store.config['routes'] if r['id'] == path.route_id)
        spec = _spec(route, store.config)
        if not spec or not spec.pinned_host_keys:
            continue
        connection = None
        try:
            if spec.proxy_command:
                proxy = spec.proxy_command.replace('%h', spec.endpoint).replace('%p', str(spec.port))
                stream = paramiko.ProxyCommand(proxy)
            else:
                stream = socket.create_connection((spec.endpoint, spec.port), timeout=6)
            connection = paramiko.Transport(stream)
            connection.start_client(timeout=8)
            key = connection.get_remote_server_key()
            if (key.get_name(), key.get_base64()) not in spec.pinned_host_keys:
                raise ValueError('Host key mismatch')
            if spec.password:
                connection.auth_password(spec.username, spec.password, fallback=False)
            else:
                loader = getattr(paramiko.PKey, 'from_path', paramiko.Ed25519Key.from_private_key_file)
                connection.auth_publickey(spec.username, loader(str(spec.identity_file)))
            if connection.is_authenticated():
                return connection
        except (OSError, paramiko.SSHException, ValueError):
            pass
        if connection:
            connection.close()
    raise ValueError('No authenticated Windows SSH route with a pinned host key')


def inspect_wsl(store, parent, entry):
    command = wsl_command(entry)
    transport = host_transport(store, parent)
    try:
        code, output = _run(transport, command + ' -c "uname -s; uname -r; id -un; cat /sys/class/net/eth0/address"')
    finally:
        transport.close()
    lines = output.splitlines()
    if code or len(lines) != 4 or lines[0] != 'Linux' or 'wsl2' not in lines[1].lower():
        raise ValueError('Cannot verify a WSL 2 Linux kernel')
    if lines[2] != entry['user']:
        raise ValueError('Unexpected Linux user')
    mac = _normalize_mac(lines[3])
    if not mac:
        raise ValueError('No usable guest eth0 MAC')
    return mac


def register_wsl(store, parent, entry):
    if store.info['machines'][parent].get('platform') != 'windows':
        raise ValueError('WSL requires a Windows host')
    mac = inspect_wsl(store, parent, entry)
    machines = store.info['machines']
    matches = [key for key, node in machines.items()
               if node.get('parent') == parent and node.get('wsl', {}).get('distribution')
               == entry['distribution']]
    target = matches[0] if matches else wsl_id(parent, entry)
    owner = store.info['mac_index'].get(mac)
    if len(matches) > 1 or owner not in (None, parent, target):
        raise ValueError('Conflicting guest identity')
    if not matches and target in machines:
        raise ValueError('MAC already belongs to a registered machine')
    print(f"{entry['distribution']} / {entry['user']} / {mac}")
    if input('登记该 WSL 2 节点？[yes/no] ').strip().lower() != 'yes':
        return

    def commit():
        node = machines.setdefault(target, {
            'name': entry['distribution'], 'mnemonic': entry['distribution'],
            'platform': 'linux', 'parent': parent, 'virtualization': 'wsl2',
            'projects': [], 'access_classification': machines[parent]['access_classification'],
            'services': '', 'aliases': []})
        node['wsl'] = entry
        if owner != parent and mac not in [alias['value'] for alias in node['aliases']]:
            node['aliases'].append({'type': 'mac', 'value': mac})
    store.mutate(commit)


def wsl_id(parent, entry):
    return 'wsl:' + parent + ':' + entry['distribution'].casefold()


def open_wsl(store, mac):
    target = mac if mac in store.info['machines'] else resolve_mac(store.info, mac)
    node = store.info['machines'][target]
    if not node.get('wsl'):
        raise ValueError('No WSL entry for this node')
    transport = host_transport(store, node['parent'])
    try:
        channel = transport.open_session(timeout=8)
        channel.get_pty()
        channel.exec_command(wsl_command(node['wsl']) + ' -i')
        import os
        import select
        import termios
        import tty
        previous = termios.tcgetattr(0)
        try:
            tty.setraw(0)
            while True:
                ready, _, _ = select.select([0, channel], [], [])
                if channel in ready:
                    data = channel.recv(65536)
                    if not data:
                        break
                    os.write(1, data)
                if 0 in ready:
                    data = os.read(0, 4096)
                    if not data:
                        break
                    channel.sendall(data)
        finally:
            termios.tcsetattr(0, termios.TCSADRAIN, previous)
    finally:
        transport.close()


def enroll(store):
    parent = resolve_mac(store.info, input('宿主机 MAC: '))
    kinds = ['wsl2', 'hyper_v', 'third_party']
    choice = numbered('虚拟机类型', ['WSL 2', 'Hyper-V', 'VMware / VirtualBox / 其他'])
    if choice < 0:
        return
    if choice == 0:
        register_wsl(store, parent, {'distribution': input('发行版名称: ').strip(),
                                     'user': input('Linux 用户: ').strip()})
        return
    mode = numbered('当前网卡接入方式', list(NETWORK_MODES.values()))
    if mode < 0:
        return
    print(add(input('可达入口的起点网卡 MAC: ').strip(), input('SSH 入口 IP: ').strip(),
              store, port=int(input('SSH 入口端口 [22]: ') or '22'),
              vm={'parent': parent, 'virtualization': kinds[choice]},
              network_mode=list(NETWORK_MODES)[mode]))
