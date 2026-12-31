"""Load and validate a portable cluster declaration.

The declaration holds *logical* hosts, capabilities and possible route edges.
Private deployment files add real endpoints through future transport adapters.
"""

from __future__ import annotations

import json
from pathlib import Path


class ConfigError(ValueError):
    pass


def load_config(path: str | Path) -> dict:
    document = json.loads(Path(path).read_text(encoding="utf-8"))
    if not isinstance(document, dict) or document.get("schema_version") != 1:
        raise ConfigError("schema_version must be 1")
    hosts = document.get("hosts")
    routes = document.get("routes")
    if not isinstance(hosts, list) or not isinstance(routes, list):
        raise ConfigError("hosts and routes must be lists")
    ids = [h.get("id") for h in hosts if isinstance(h, dict)]
    if len(ids) != len(hosts) or any(not isinstance(i, str) or not i for i in ids):
        raise ConfigError("each host needs a nonempty string id")
    if len(ids) != len(set(ids)):
        raise ConfigError("duplicate host id")
    host_ids = set(ids)
    route_ids = set()
    for route in routes:
        if not isinstance(route, dict):
            raise ConfigError("route must be an object")
        if route.get("from") not in host_ids or route.get("to") not in host_ids:
            raise ConfigError(f"unknown route endpoint: {route.get('id')}")
        rid = route.get("id")
        if not isinstance(rid, str) or not rid or rid in route_ids:
            raise ConfigError("route ids must be unique nonempty strings")
        route_ids.add(rid)
        if route.get("transport") not in {"ssh", "rdp", "vnc", "winrm"}:
            raise ConfigError(f"unsupported transport: {rid}")
        if not isinstance(route.get("priority", 1), (int, float)) or route.get("priority", 1) < 0:
            raise ConfigError(f"invalid priority: {rid}")
    for host in hosts:
        if not isinstance(host.get("capabilities", []), list):
            raise ConfigError(f"capabilities must be a list: {host['id']}")
    return document
