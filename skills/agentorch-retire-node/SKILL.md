---
name: agentorch-retire-node
description: Remove or retire an AgentOrch node after checking project dependencies, routes, credentials, tunnels, and historical evidence.
---

# Retire a node

1. Identify the node by verified MAC or stable device ID. List every dependent project, child VM, OS node, cluster member, route, tunnel, topology link, credential reference, and host-key reference.
2. If a project still uses the node, remove that dependency only when the user requested it. Stop before deleting a node that still has an unhandled dependent project or child. An idle node may be retained for later reuse.
3. Remove or reparent dependent graph records and routes coherently. For a cluster manager, designate and verify a replacement before removing the manager. Do not leave dangling `mac_index` aliases or topology links.
4. Revoke a dedicated remote tunnel account, key, listener, or scheduled reconnection only when the user's requested retirement includes that external change. Verify that shared VPS services and other nodes remain operational. Do not assume local JSON deletion performs remote revocation.
5. Validate JSON, graph serialization, dashboard expansion, and unaffected routes. Keep a concise non-secret retirement record with evidence and date. Report any external cleanup that remains outstanding.
