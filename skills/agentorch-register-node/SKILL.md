---
name: agentorch-register-node
description: Add a verified node and its routes, ownership, project dependencies, and topology links to AgentOrch's private configuration.
---

# Register a node

1. Use the discovery evidence and `docs/topology-schema.md`. Reuse an existing computer when any verified MAC matches its alias set. Never create a second computer for another interface of the same host.
2. Write the smallest connection parameters to `$AGENTORCH_AUTH_DIR/AgentOrch.json`. Use the same field names and credential references as existing routes. Do not store information that can be queried after connection. Keep secrets out of repository files, logs, tests, and HTTP responses.
3. Write mnemonic, service summary, project membership, MAC aliases, cluster membership, parent VM, OS list, subnet, and directional-link evidence to `$AGENTORCH_AUTH_DIR/AgentOrchInfo.json`. Register every new computer MAC in `mac_index`. Represent routers and switches by subnet envelopes rather than dashboard nodes.
4. For a cluster, add the cluster and manager before members. For dual boot, list only confirmed operating systems. For a VM, specify the actual host and hypervisor. Mark directional links explicitly and distinguish physical or logical links from management routes.
5. Validate JSON, uniqueness, references, graph serialization, and all dashboard expansion levels. Run an authenticated, read-only route probe for each new management path. If the path cannot be checked, leave its status unknown and record why.
6. Report the affected projects, newly available paths, unresolved evidence, and where the node appears in the dashboard.

## Virtual machine enrollment

Follow the virtual machine enrollment procedure below. Select the registered host by MAC. Record the hypervisor for inventory and choose the access method independently for each adapter. Use the source adapter that can actually reach the endpoint. Verify the guest SSH key and account before accepting the record. Repeat for additional adapters.

| Adapter mode | Enrollment method |
| --- | --- |
| WSL 2 | Select the Windows host, distribution and Linux user. Use the host account that owns the distribution. The host launches Bash with `wsl.exe --distribution NAME --user USER --exec /bin/bash`. Use the registered host account to reconnect. |
| Bridged or external switch | Use the guest LAN IP and SSH port from a node on a reachable network. |
| Dedicated NIC or PCI passthrough | Use the guest's own physical interface address. Check the actual VLAN and routing. |
| Host only or internal switch | Use the host or another authorized source attached to that network. |
| Isolated or private switch | Use a reachable guest on the same switch. Without a reachable source, record inventory only. |
| NAT | Use the private guest IP from a source that can reach the NAT subnet. |
| NAT with port mapping | Use the forwarding address and published port. Verify the guest key through that endpoint. Record the management route without a direct SSH element. |

Use the same network modes for Hyper-V, VMware, VirtualBox and other hypervisors. A reverse tunnel is a separate management route. Verify each direct direction independently.
