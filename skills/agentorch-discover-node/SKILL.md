---
name: agentorch-discover-node
description: Discover and verify a computer, subnet boundary, operating system, or virtual machine before registering it in AgentOrch.
---

# Discover a node

1. Read `docs/topology-schema.md` and the relevant existing knowledge-base record. Identify the project's use for the node and any existing MAC aliases or topology identifier.
2. Record evidence with its source, time, vantage point, protocol, port, and result. Discover interfaces and MACs on the authenticated host when possible. Match every verified MAC alias to exactly one computer. Do not create router or switch dashboard nodes.
3. Check local route selection, gateway, neighbor table, and available LLDP data. Probe only relevant endpoints. A traceroute can show layer-3 hops; it cannot identify a layer-2 switch. Label an unverified switch as a logical aggregation segment.
4. Test directions separately. An outbound SSH connection, reverse tunnel, or successful client connection does not prove inbound reachability. Verify a full management path with authentication, not only an open TCP port.
5. For dual-boot hosts, identify each installed OS and which one is running. For virtual machines, identify the host and hypervisor type. For clusters, identify the management node and member dependencies.
6. Produce a proposed node and link record with confirmed fields, unknown fields, project membership, and evidence. Do not modify private configuration during discovery unless the user also requested registration.
