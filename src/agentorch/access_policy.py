"""Authorize management routes separately from credential-free reachability probes."""

from __future__ import annotations

from dataclasses import dataclass


@dataclass(frozen=True)
class NodeTrust:
    node_id: str
    classification: str  # public or private
    controller: bool = False


@dataclass(frozen=True)
class Grant:
    source: str
    target: str
    purpose: str
    expires_at: float


@dataclass(frozen=True)
class ManagementPath:
    origin: str
    hops: tuple[str, ...]
    target: str
    credential_holder: str


def path_allowed(path: ManagementPath, nodes: dict[str, NodeTrust],
                 grants: list[Grant], now: float) -> bool:
    """A public hop carries bytes but never becomes the management principal."""
    origin = nodes.get(path.origin)
    target = nodes.get(path.target)
    if not origin or not target or any(hop not in nodes for hop in path.hops):
        return False
    if path.credential_holder != path.origin:
        return False
    if any(nodes[hop].classification == 'public' and hop == path.credential_holder
           for hop in path.hops):
        return False
    if origin.controller:
        return True
    return allowed(origin, target, 'manage', grants, now)


def allowed(source: NodeTrust, target: NodeTrust, operation: str,
            grants: list[Grant], now: float) -> bool:
    if operation == 'probe':
        return True
    if operation != 'manage':
        return False
    if source.classification == 'private':
        return True
    if source.classification != 'public':
        return False
    return any(grant.source == source.node_id and grant.target == target.node_id
               and grant.purpose == operation and grant.expires_at > now
               for grant in grants)
