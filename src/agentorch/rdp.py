"""Controller-owned, parameterized FreeRDP launcher.

Profiles and credentials are supplied by the caller from private storage. This
module never sends credential values to the dashboard or a remote jump host.
"""

from __future__ import annotations

import os
import shlex
import shutil
import socket
import subprocess
import threading
import time
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path

from .network_path import path_kind


class RdpUnavailable(RuntimeError):
    pass


_sessions: dict[str, subprocess.Popen] = {}
_session_lock = threading.Lock()
_starting: set[str] = set()


def reachable(host: str, port: int, timeout: float = 2) -> bool:
    try:
        with socket.create_connection((host, port), timeout=timeout):
            return True
    except OSError:
        return False


def _free_port() -> int:
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0))
        return int(sock.getsockname()[1])


def _existing_client(node_id: str) -> int | None:
    """Find a session after a dashboard restart without starting a duplicate."""
    title = f'/t:AgentOrch-{node_id[-8:]}'.encode()
    proc = Path('/proc')
    if not proc.is_dir():
        return None
    for entry in proc.iterdir():
        if not entry.name.isdigit():
            continue
        try:
            argv = (entry/'cmdline').read_bytes().split(b'\0')
            if argv and Path(os.fsdecode(argv[0])).name.startswith('xfreerdp') and title in argv:
                return int(entry.name)
        except (OSError, ValueError):
            continue
    return None


def _tunnel(candidate: dict, route: dict, credential: dict, host_key: dict,
            config: dict | None = None):
    key = credential.get('identity_file')
    password = credential.get('password')
    username = credential.get('username') or route.get('username')
    if not (key or password) or not username:
        raise RdpUnavailable('No controller-owned SSH identity for access route')
    port = _free_port()
    command = ['ssh', '-F', '/dev/null', '-N', '-T',
               '-p', str(route['port']), '-o', 'IdentitiesOnly=yes',
               '-o', 'BatchMode='+('no' if password else 'yes'), '-o', 'StrictHostKeyChecking=yes',
               '-o', 'ExitOnForwardFailure=yes', '-o', 'ServerAliveInterval=15',
               '-o', 'ServerAliveCountMax=2', '-o', 'ConnectTimeout=4']
    environment = os.environ.copy()
    if key:
        command += ['-i', key]
    if password:
        helper = Path(__file__).resolve().parents[2]/'.runtime/sshpass'
        executable = str(helper) if os.access(helper, os.X_OK) else shutil.which('sshpass')
        if not executable:
            raise RdpUnavailable('Password SSH adapter unavailable')
        command = [executable, '-e', *command]
        environment['SSHPASS'] = password
    alias = host_key.get('alias')
    if alias:
        command += ['-o', 'HostKeyAlias='+alias]
    proxy_id = route.get('probe',{}).get('proxy_route')
    if proxy_id:
        if not config:
            raise RdpUnavailable('Proxy route configuration is missing')
        jump = next((item for item in config['routes'] if item['id']==proxy_id),None)
        jump_credential = config.get('credentials',{}).get(jump.get('credential'),{}) if jump else {}
        jump_key = jump_credential.get('identity_file')
        if not jump or not jump_key or not jump.get('username'):
            raise RdpUnavailable('Proxy route identity is missing')
        jump_alias = config.get('host_keys',{}).get(jump.get('host_key'),{}).get('alias')
        proxy = ['ssh','-F','/dev/null','-i',jump_key,'-p',str(jump['port']),
                 '-o','IdentitiesOnly=yes','-o','BatchMode=yes',
                 '-o','StrictHostKeyChecking=yes','-o','ConnectTimeout=4']
        if jump_alias:
            proxy += ['-o','HostKeyAlias='+jump_alias]
        proxy += ['-W',route['probe'].get('proxy_endpoint','%h:%p'),
                  f"{jump['username']}@{jump['endpoint']}"]
        command += ['-o','ProxyCommand='+shlex.join(proxy)]
    command += ['-L', f"127.0.0.1:{port}:{candidate['endpoint']}:{candidate['port']}",
                f"{username}@{route['endpoint']}"]
    process = subprocess.Popen(command, stdin=subprocess.DEVNULL,
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                               start_new_session=True, env=environment)
    for _ in range(24):
        if process.poll() is not None:
            break
        if reachable('127.0.0.1', port, .3):
            return process, port
        time.sleep(.15)
    process.terminate()
    raise RdpUnavailable('SSH display tunnel could not be established')


def display_candidates(node_id: str, config: dict) -> list[dict]:
    """Preserve explicit forwards and derive a loopback RDP path per target SSH route."""
    profile = config.get('rdp_sessions', {}).get(node_id)
    if not profile:
        return []
    machine = config.get('nodes', {}).get(node_id, {})
    if machine.get('platform') == 'linux':
        return []
    candidates = list(profile.get('candidates', []))
    registered = {item.get('access_route') for item in candidates}
    for route in config.get('routes', []):
        if route.get('target') != node_id or route.get('protocol') != 'ssh':
            continue
        if route.get('probe', {}).get('identity_only') or route['id'] in registered:
            continue
        credential = config.get('credentials', {}).get(route.get('credential'), {})
        if not (credential.get('identity_file') or credential.get('password')):
            continue
        if route.get('host_key') not in config.get('host_keys', {}):
            continue
        candidates.append({'access_route': route['id'], 'endpoint': '127.0.0.1',
                           'port': profile.get('desktop_port', 3389)})
    return candidates


def candidate_id(node_id: str, index: int) -> str:
    return f'rdp:{node_id}:{index}'


def _preflight(index: int, candidate: dict, config: dict):
    start = time.monotonic()
    if not candidate.get('access_route'):
        if path_kind(candidate['endpoint'],candidate['port']) == 'overlay':
            return index, None, None, None
        if reachable(candidate['endpoint'], candidate['port']):
            return index, time.monotonic()-start, (candidate['endpoint'],candidate['port']), None
        return index, None, None, None
    route = next((item for item in config['routes'] if item['id']==candidate['access_route']),None)
    if not route:
        return index, None, None, None
    try:
        tunnel, port = _tunnel(candidate,route,
                              config.get('credentials',{}).get(route.get('credential'),{}),
                              config.get('host_keys',{}).get(route.get('host_key'),{}),config)
        return index, time.monotonic()-start, ('127.0.0.1',port), tunnel
    except RdpUnavailable:
        return index, None, None, None


def candidate_availability(node_id: str, config: dict) -> dict[str, bool]:
    """Probe all transport candidates independently for graph refresh."""
    profile = config.get('rdp_sessions', {}).get(node_id)
    if not profile:
        return {}
    candidates = display_candidates(node_id, config)
    if not candidates:
        return {}
    with ThreadPoolExecutor(max_workers=min(6,len(candidates))) as pool:
        results = list(pool.map(lambda entry: _preflight(entry[0],entry[1],config),
                                enumerate(candidates)))
    states = {}
    for index,latency,_,tunnel in results:
        states[candidate_id(node_id,index)] = latency is not None
        if tunnel:
            tunnel.terminate()
    return states


def available(node_id: str, config: dict) -> bool:
    return any(candidate_availability(node_id,config).values())


def _password(profile: dict, credentials: dict, display: str) -> str:
    mode = profile.get('password_mode', 'prompt')
    if mode == 'empty':
        return ''
    if mode.startswith('credential:'):
        secret = credentials.get(mode.split(':', 1)[1], {}).get('password')
        if secret is None:
            raise RdpUnavailable('RDP credential reference is missing')
        return secret
    if mode == 'prompt':
        if not shutil.which('zenity'):
            raise RdpUnavailable('Desktop password prompt is unavailable')
        result = subprocess.run(['zenity', '--password', '--title=RDP password'],
                                env={**os.environ, 'DISPLAY': display},
                                capture_output=True, timeout=120, check=False)
        if result.returncode:
            raise RdpUnavailable('RDP password entry cancelled')
        return result.stdout.decode().rstrip('\r\n')
    raise RdpUnavailable('Unsupported RDP password mode')


def _prepare_remote_display(profile: dict, config: dict) -> None:
    """Apply an explicitly configured, fixed Windows display-idle action."""
    preparation = profile.get('before_connect')
    if not preparation:
        return
    if preparation.get('action') != 'windows_display_idle':
        raise RdpUnavailable('Unsupported pre-connect action')
    seconds = int(preparation.get('seconds', 0))
    if not 10 <= seconds <= 3600:
        raise RdpUnavailable('Invalid display idle seconds')
    route = next((item for item in config['routes']
                  if item['id'] == preparation.get('access_route')), None)
    if not route or route.get('protocol') != 'ssh':
        raise RdpUnavailable('Missing display setup access route')
    credentials = config.get('credentials', {}).get(route.get('credential'), {})
    key = credentials.get('identity_file')
    if not key:
        raise RdpUnavailable('Missing display setup identity')
    alias = config.get('host_keys', {}).get(route.get('host_key'), {}).get('alias')
    command = ['ssh', '-F', '/dev/null', '-i', key, '-p', str(route['port']),
               '-o', 'IdentitiesOnly=yes', '-o', 'BatchMode=yes',
               '-o', 'StrictHostKeyChecking=yes', '-o', 'ConnectTimeout=4']
    if alias:
        command += ['-o', 'HostKeyAlias='+alias]
    command += [f"{route['username']}@{route['endpoint']}",
                f'powercfg -setacvalueindex SCHEME_CURRENT SUB_VIDEO VIDEOIDLE {seconds}; '
                'if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }; '
                'powercfg -setactive SCHEME_CURRENT; exit $LASTEXITCODE']
    for attempt in range(2):
        try:
            result = subprocess.run(command, capture_output=True, timeout=12, check=False)
        except (OSError, subprocess.TimeoutExpired):
            result = None
        if result is not None and result.returncode == 0:
            return
        if attempt == 0:
            time.sleep(.5)
    # Display-idle adjustment is an optional quality setting.  A transient
    # failure on this SSH command must not block a separately verified RDP path.
    return


def _command(profile: dict, node_id: str, username: str,
             endpoint: tuple[str, int]) -> list[str]:
    certificate = profile.get('certificate', 'tofu')
    if certificate not in ('tofu', 'deny') and not certificate.startswith('fingerprint:'):
        raise RdpUnavailable('Unsupported RDP certificate policy')
    command = ['xfreerdp', f'/v:{endpoint[0]}:{endpoint[1]}', f'/u:{username}',
               '/from-stdin:force', '/cert:'+certificate, '/size:1600x1024',
               '/audio-mode:2', '+clipboard', '-decorations',
               f'/t:AgentOrch-{node_id[-8:]}']
    if profile.get('graphics') == 'legacy':
        command += ['/bpp:24', '/sec:'+profile.get('security', 'rdp')]
    else:
        command += ['/bpp:32', '/gfx', '/gdi:hw', '/network:lan']
    return command


def _authenticated(command: list[str], password: str, display: str) -> bool:
    """Use FreeRDP's protocol/authentication check, without opening a window."""
    # A transport timeout can occur during Windows session handoff.  Retry that
    # candidate once; an explicit authentication rejection must still fall
    # through to the next candidate immediately.
    for attempt in range(2):
        try:
            result = subprocess.run(command+['/auth-only'],
                                    input=(password+'\n').encode(),
                                    stdout=subprocess.DEVNULL, stderr=subprocess.PIPE,
                                    env={**os.environ, 'DISPLAY': display},
                                    timeout=15, check=False)
        except (OSError, subprocess.TimeoutExpired):
            if attempt == 0:
                time.sleep(.5)
                continue
            return False
        if result.returncode == 0:
            return True
        diagnostic = result.stderr.decode(errors='replace').lower()
        if attempt == 0 and ('transport' in diagnostic or 'timed out' in diagnostic
                             or 'network disconnect' in diagnostic):
            time.sleep(.5)
            continue
        return False
    return False


def _confirm_empty_login(client: subprocess.Popen, display: str) -> None:
    """Confirm a passwordless Windows login only when its profile requests it."""
    if not shutil.which('xdotool'):
        return
    environment={**os.environ,'DISPLAY':display}
    for _ in range(30):
        if client.poll() is not None:
            return
        try:
            result=subprocess.run(['xdotool','search','--pid',str(client.pid)],
                                  capture_output=True,env=environment,timeout=2)
            windows=result.stdout.decode().split()
            if result.returncode==0 and windows:
                time.sleep(2)
                if client.poll() is None:
                    subprocess.run(['xdotool','windowactivate',windows[0]],
                                   stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,
                                   env=environment,timeout=2,check=False)
                    subprocess.run(['xdotool','key','--window',windows[0],'Return'],
                                   stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,
                                   env=environment,timeout=2,check=False)
                return
        except (OSError,subprocess.TimeoutExpired):
            return
        time.sleep(.3)


def _launch(node_id: str, config: dict, display: str = ':0',
            candidate_links: dict[str,list[str]] | None = None,
            link_states: dict[str,str] | None = None) -> dict:
    """Select a reachable path, then open a 1600x1024 direct-display session."""
    profiles = config.get('rdp_sessions', {})
    if node_id not in profiles:
        raise RdpUnavailable('No RDP profile for this node')
    with _session_lock:
        prior = _sessions.get(node_id)
        if prior and prior.poll() is None:
            return {'node': node_id, 'client_pid': prior.pid, 'already_running': True}
    existing = _existing_client(node_id)
    if existing:
        return {'node': node_id, 'client_pid': existing, 'already_running': True}
    if not shutil.which('xfreerdp') or not shutil.which('xdpyinfo'):
        raise RdpUnavailable('FreeRDP or X display tools are unavailable')
    if subprocess.run(['xdpyinfo', '-display', display], stdout=subprocess.DEVNULL,
                      stderr=subprocess.DEVNULL, timeout=4).returncode:
        raise RdpUnavailable('Local desktop is unavailable')
    profile = profiles[node_id]
    chosen = None
    tunnel = None
    credentials = config.get('credentials', {})
    _prepare_remote_display(profile, config)
    password = _password(profile, credentials, display)
    username = profile['username']
    if username.startswith('credential:'):
        username = credentials.get(username.split(':', 1)[1], {}).get('username')
    if not username:
        raise RdpUnavailable('RDP username is missing')
    entries=[]
    candidates = display_candidates(node_id, config)
    for index,candidate in enumerate(candidates):
        if candidate_links is not None:
            links=candidate_links.get(candidate_id(node_id,index),[])
            if not links or any((link_states or {}).get(link)!='online' for link in links):
                continue
        entries.append((index,candidate))
    if not entries:
        raise RdpUnavailable('No graph-available RDP path')
    measured=[]
    with ThreadPoolExecutor(max_workers=min(6,len(entries))) as pool:
        futures=[pool.submit(_preflight,index,candidate,config) for index,candidate in entries]
        for order,future in enumerate(as_completed(futures)):
            index,latency,endpoint,process=future.result()
            if latency is not None:
                candidate_profile=candidates[index]
                relayed=bool(candidate_profile.get('access_route')) or \
                    path_kind(candidate_profile['endpoint'],candidate_profile['port'])=='overlay'
                measured.append((relayed,
                                 order,index,endpoint,process))
    measured.sort(key=lambda item:(item[0],item[1]))
    try:
        for _,_,_,endpoint,process in measured:
            if _authenticated(_command(profile,node_id,username,endpoint),password,display):
                chosen,tunnel=endpoint,process
                break
    finally:
        for _,_,_,_,process in measured:
            if process and process is not tunnel:
                process.terminate()
    if not chosen:
        raise RdpUnavailable('No RDP path passed authentication')
    try:
        command = _command(profile,node_id,username,chosen)
        log_dir = Path(os.environ.get('XDG_RUNTIME_DIR', '/tmp'))/'agentorch-rdp'
        log_dir.mkdir(mode=0o700, parents=True, exist_ok=True)
        log_dir.chmod(0o700)
        log_path = log_dir/'freerdp.log'
        log_path.touch(mode=0o600, exist_ok=True)
        log_path.chmod(0o600)
        with log_path.open('ab') as log:
            client = subprocess.Popen(command, stdin=subprocess.PIPE, stdout=log,
                                      stderr=subprocess.STDOUT,
                                      env={**os.environ, 'DISPLAY': display},
                                      start_new_session=True)
        assert client.stdin is not None
        client.stdin.write((password+'\n').encode())
        client.stdin.close()
        with _session_lock:
            _sessions[node_id] = client
        if profile.get('confirm_empty_login') and profile.get('password_mode')=='empty':
            threading.Thread(target=_confirm_empty_login,args=(client,display),
                             daemon=True).start()
    except Exception:
        if tunnel:
            tunnel.terminate()
        raise
    def cleanup():
        try:
            lease_seconds = int(profile.get('lease_seconds', 43200))
            if not 60 <= lease_seconds <= 86400:
                lease_seconds = 43200
            try:
                client.wait(timeout=lease_seconds)
            except subprocess.TimeoutExpired:
                client.terminate()
                client.wait(timeout=10)
        finally:
            if tunnel:
                tunnel.terminate()
            with _session_lock:
                if _sessions.get(node_id) is client:
                    _sessions.pop(node_id, None)
    threading.Thread(target=cleanup, daemon=True).start()
    return {'node': node_id, 'client_pid': client.pid}


def launch(node_id: str, config: dict, display: str = ':0',
           candidate_links: dict[str,list[str]] | None = None,
           link_states: dict[str,str] | None = None) -> dict:
    """Acquire a per-node launch lease and start or reuse its RDP client."""
    with _session_lock:
        if node_id in _starting:
            raise RdpUnavailable('RDP session is already starting')
        _starting.add(node_id)
    try:
        return _launch(node_id, config, display, candidate_links, link_states)
    finally:
        with _session_lock:
            _starting.discard(node_id)
