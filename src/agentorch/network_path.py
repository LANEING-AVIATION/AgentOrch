"""Classify the controller's current route to a candidate endpoint."""

from __future__ import annotations

import json
from pathlib import Path
import socket
import subprocess


VIRTUAL_KINDS = {'tun', 'tap', 'wireguard', 'vxlan', 'gre', 'ipip'}


def _physical_reachable(endpoint: str, port: int) -> bool:
    """Check whether an active physical NIC can reach the port without a TUN."""
    try:
        links=json.loads(subprocess.run(
            ['ip','-j','-d','link','show'],capture_output=True,text=True,
            timeout=2,check=True).stdout)
        for link in links:
            if link.get('link_type')!='ether' or 'UP' not in link.get('flags',[]):
                continue
            if not (Path('/sys/class/net')/link['ifname']/'device').exists():
                continue
            if link.get('linkinfo',{}).get('info_kind') in VIRTUAL_KINDS:
                continue
            with socket.socket() as sock:
                sock.settimeout(1)
                sock.setsockopt(socket.SOL_SOCKET,socket.SO_BINDTODEVICE,
                                (link['ifname']+'\0').encode())
                try:
                    sock.connect((endpoint,port))
                    return True
                except OSError:
                    pass
    except (OSError,ValueError,TypeError,KeyError,subprocess.SubprocessError):
        pass
    return False


def path_kind(endpoint: str, port: int | None = None) -> str:
    """Return direct, overlay, or unknown; never infer a remote physical hop."""
    try:
        route = json.loads(subprocess.run(
            ['ip', '-j', 'route', 'get', endpoint], capture_output=True,
            text=True, timeout=2, check=True).stdout)[0]
        device = route.get('dev')
        if not device:
            return 'unknown'
        link = json.loads(subprocess.run(
            ['ip', '-j', '-d', 'link', 'show', 'dev', device],
            capture_output=True, text=True, timeout=2, check=True).stdout)[0]
        kind = link.get('linkinfo', {}).get('info_kind')
        if kind in VIRTUAL_KINDS or link.get('link_type') == 'none':
            return 'direct' if port and _physical_reachable(endpoint,port) else 'overlay'
        return 'direct'
    except (OSError, ValueError, TypeError, IndexError, KeyError, subprocess.SubprocessError):
        return 'unknown'
