"""Static candidate planning; runtime authentication probes come next."""

from __future__ import annotations

from heapq import heappop, heappush

from .access_policy import Grant, ManagementPath, NodeTrust, path_allowed


def candidate_route(config: dict, source: str, target: str, transport: str = "ssh") -> list[dict]:
    host_ids = {host["id"] for host in config["hosts"]}
    if source not in host_ids or target not in host_ids:
        raise ValueError("unknown source or target")
    if source == target:
        return []
    edges: dict[str, list[dict]] = {host: [] for host in host_ids}
    for route in config["routes"]:
        if route["transport"] == transport:
            edges[route["from"]].append(route)
    queue: list[tuple[float, int, str, list[dict]]] = [(0, 0, source, [])]
    best: dict[str, float] = {}
    counter = 0
    while queue:
        cost, _, host, path = heappop(queue)
        if host in best and best[host] <= cost:
            continue
        best[host] = cost
        if host == target:
            return path
        for edge in edges[host]:
            counter += 1
            heappush(queue, (cost + edge.get("priority", 1), counter, edge["to"], path + [edge]))
    return []


def authorized_management_route(config: dict, source: str, target: str,
                                nodes: dict[str, NodeTrust], grants: list[Grant],
                                now: float, transport: str = 'ssh') -> list[dict]:
    """Plan only when the origin owns the credential and any public hop only relays."""
    path = candidate_route(config, source, target, transport)
    if not path:
        return []
    hops = tuple(edge['to'] for edge in path[:-1])
    declaration = ManagementPath(source, hops, target, source)
    return path if path_allowed(declaration, nodes, grants, now) else []
