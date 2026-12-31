"""Canonical node/element topology vocabulary.

Nodes are computers, VMs, or abstract clusters.  Elements describe one
source network adapter dialing one target IP.  An element is directed; two
verified elements, one in each direction, form a bidirectional visual link.
Reverse tunnels are management routes and do not create reverse elements.
"""

from __future__ import annotations

from dataclasses import dataclass
import ipaddress
import re


MAC = re.compile(r'^(?:[0-9a-f]{2}:){5}[0-9a-f]{2}$')


@dataclass(frozen=True)
class Element:
    id: str
    source_mac: str
    target_ip: str
    target: str
    protocol: str = 'ssh'
    port: int = 22

    @classmethod
    def from_dict(cls, value: dict) -> 'Element':
        element = cls(value['id'], value['source_mac'].lower(), value['target_ip'],
                      value['target'], value.get('protocol', 'ssh'),
                      int(value.get('port', 22)))
        if not MAC.fullmatch(element.source_mac):
            raise ValueError(f'element {element.id}: invalid source MAC')
        address = ipaddress.ip_address(element.target_ip)
        if address.is_unspecified or address.is_multicast or address.is_loopback:
            raise ValueError(f'element {element.id}: invalid target IP')
        if element.protocol not in ('ssh', 'winrm') or not 1 <= element.port <= 65535:
            raise ValueError(f'element {element.id}: invalid protocol or port')
        return element


def validate_sections(config: dict, info: dict) -> None:
    """Reject ambiguous identities and broken element references."""
    nodes = config.get('nodes', {})
    aliases = info.get('mac_index', {})
    for node_id, node in nodes.items():
        kind = node.get('kind', 'computer')
        if kind not in ('computer', 'virtual_machine', 'cluster'):
            raise ValueError(f'node {node_id}: invalid kind')
        if kind == 'cluster':
            if node_id.startswith('cluster:') is False:
                raise ValueError(f'node {node_id}: cluster ID must start with cluster:')
            continue
        if node_id not in info.get('machines', {}):
            raise ValueError(f'node {node_id}: missing machine metadata')
        if kind == 'virtual_machine' and not node.get('parent'):
            raise ValueError(f'node {node_id}: VM parent is required')
        if node.get('parent') and node['parent'] not in nodes:
            raise ValueError(f'node {node_id}: parent is missing')
    seen = set()
    for raw in config.get('elements', []):
        element = Element.from_dict(raw)
        if element.id in seen:
            raise ValueError(f'duplicate element ID: {element.id}')
        seen.add(element.id)
        if element.source_mac not in aliases:
            raise ValueError(f'element {element.id}: source MAC is unregistered')
        if aliases[element.source_mac] not in nodes or element.target not in nodes:
            raise ValueError(f'element {element.id}: endpoint node is missing')
        if aliases[element.source_mac] == element.target:
            raise ValueError(f'element {element.id}: self-loop is not a network edge')


def ssh_directions(config: dict, info: dict) -> dict[frozenset[str], dict[str, str]]:
    """Return the directed SSH elements for each physical computer pair.

    A WinRM element or a reverse SSH tunnel is intentionally excluded.  The
    caller overlays live per-element probes before animating any lane.
    """
    validate_sections(config, info)
    result: dict[frozenset[str], dict[str, str]] = {}
    for raw in config.get('elements', []):
        element = Element.from_dict(raw)
        if element.protocol != 'ssh':
            continue
        source = info['mac_index'][element.source_mac]
        pair = frozenset((source, element.target))
        result.setdefault(pair, {})[element.id] = f'{source}>{element.target}'
    return result
