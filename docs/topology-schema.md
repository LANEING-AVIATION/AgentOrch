# Private topology configuration

The private source of truth is split by purpose:

- `$AGENTORCH_AUTH_DIR/AgentOrch.json` holds minimal connection routes and credential references.
- `$AGENTORCH_AUTH_DIR/AgentOrchInfo.json` holds computer identity, display information, project dependencies, clusters, subnet envelopes, and directional topology links.

## Node and element sections

`AgentOrch.json` has a `nodes` section followed by an `elements` section. This
is analogous to the node/element division of an INP mesh: a node gives a
stable endpoint identity; an element names one particular connection attempt.
The remaining sections (`credentials`, `host_keys`, `routes`, `tunnels`, and
`rdp_sessions`) are generated or managed connection implementation details.
The Java controller reads the private registry. The enrollment UI is planned.

Each `nodes` entry has `kind: computer | virtual_machine | cluster`.
WSL 2 uses a stable key `wsl:<parent>:<casefolded distribution>` and a Linux platform. Its machine metadata includes `wsl.distribution` and `wsl.user`. Register an exclusive guest MAC as an alias. Shared addresses stay with the host. The host command is a management entry without a network element. For other VMs, `elements[].network_mode` records bridged, dedicated, host_only, isolated or nat per connection. A NAT port mapping uses `routes[].network_mode: nat_forward` with the actual forwarding endpoint and port.
Computers and VMs use their primary MAC as the key; additional verified MACs
resolve through `AgentOrchInfo.json`'s `mac_index`. A VM has `parent` pointing
to its host. An abstract cluster uses `cluster:<cluster-id>` and has no MAC;
its manager and members remain ordinary computer nodes. Execution `platform`
remains only `windows` or `linux` on actual computers.

Each `elements` entry has a unique `id`, `source_mac`, `target_ip`, `target`,
`protocol`, and `port`. `source_mac` is the actual network adapter used for
the attempt, including a verified host-owned virtual adapter. `target` is the
canonical target computer MAC. Multiple elements may connect the same pair
through different adapters or target addresses. Dynamic source IPs are queried
at run time rather than treated as identity. A bidirectional LAN link is two
directed elements whose source and target are reversed, after both directions
have been tested.

For `protocol: ssh`, a lit direction means that the named source adapter can
directly initiate a TCP connection to the target's SSH service and that SSH
server identity has been verified; valid target credentials are still needed
for management. A `winrm` or RDP element does not prove an SSH direction.
Reverse tunnels and relayed management routes are kept in `routes`/`tunnels`;
they may make a target manageable from the controller but do not create a
reverse direct SSH element. The dashboard must not infer a direct element from
an authenticated management route, a reverse tunnel, or a router hop.

`machines` is keyed by a computer's primary verified MAC. Additional verified MAC addresses belong in its `aliases` and `mac_index` and resolve to the same computer. `parent` identifies a VM's host. `virtualization` records `hyper_v`, `wsl2`, or a third-party hypervisor. `operating_systems` is an optional list for dual-boot computers; only one OS is active at a time. `projects` lists every Codex project that uses the node. An empty list means idle.

The node execution platform vocabulary is exactly `windows` or `linux`. `platform` records a verified current platform for a single-OS computer. A dual-boot computer has one physical MAC identity and an `operating_systems` list containing only those two values; the active platform must be observed at run time and must not be inferred from a stored route. A VM is a computer with a `parent` and `virtualization` relationship, not a third execution platform. A cluster is an abstract group, not an execution platform. Windows uses the highest installed compatible PowerShell, preferring PowerShell 7; Linux uses Bash. Do not populate an unknown platform by guessing from a machine name or service.

`access_classification` is `public` or `private`. A public node may run credential-free network probes, and may hold only a narrowly scoped outbound relay identity that cannot manage the VPS or other private nodes. A public node must not persist credentials for private-node management. A management action from a public node requires a controller-issued, target-scoped, expiring grant for that attempt. Private nodes may retain authorized long-lived credentials. A probe result never grants management access by itself.

`clusters` maps a stable cluster ID to `name`, `manager`, and `members`. The dashboard shows the cluster as a first-level card, then its management node, then ordinary members. External links terminate at the cluster card; the cluster card connects to the manager, and expanded ordinary members align in one vertical column. A cluster manager is also a computer and retains its MAC identity.

`network_links` is a list of records with unique `id`, `from`, `to`, `direction` (`forward`, `reverse`, or `bidirectional`), `label`, and `evidence`. `status_probe` is optional and may refer only to an implemented probe whose success genuinely supports that directional link. Missing evidence leaves link status unknown. A route in `AgentOrch.json` describes a management access path; it does not, by itself, prove every physical hop or the reverse direction.

For a bidirectional physical-machine link, `reverse_route_ids` names verified management probes for the reverse lane; the forward lane may aggregate source-bound `outbound_paths`. `physical_endpoint: true` attaches both lanes to the real machine card and displays the link only while both machine cards are expanded and visible. It must not be redirected to a cluster abstraction: a cluster manager can separately manage a machine outside its cluster.

`outbound_paths` in `AgentOrch.json` records distinct paths that share a source and destination but use different source network interfaces. Each path has a unique `id`, `source`, `target`, `direction`, `source_interface`, last observed `source_address`, `network_boundary`, destination `endpoint` and `port`, and `probe_via` (an authenticated management route to the source). The source address is resolved again from the named interface on each probe, so DHCP changes do not turn a valid path into a stale static route. A source-bound TCP probe proves only that port is reachable from that interface; it does not prove target management authorization. Keep intermediate routers as a `network_boundary` description, not as nodes. The dashboard merges paths with the same source and destination into one link and marks it reachable if any path is reachable. Probe identities and per-path results remain separate internally.

`rdp_sessions` in `AgentOrch.json` maps a Windows machine's canonical MAC to RDP launch parameters: `username` (literal or `credential:<id>`), `password_mode` (`empty`, `prompt`, or `credential:<id>`), ordered `candidates`, `graphics`, and optional `security`, `certificate`, `lease_seconds`, and `before_connect`. A candidate supplies `endpoint`, `port`, and optionally an SSH `access_route` whose local controller credential opens an ephemeral local forward. `before_connect` currently supports the named `windows_display_idle` action with `access_route` and `seconds`; it runs only from the controller, when explicitly configured. The dashboard receives only an `rdp_available` boolean per node; the private profile and secret values never enter graph or state responses. Online nodes with an RDP profile expose a Connect button, and the backend checks reachability again before launch. All display profiles are direct, 1600×1024, and borderless; the graphics and security settings remain per host.

For a verified passwordless Windows login that still shows a confirmation screen, `confirm_empty_login: true` sends one Enter to the newly created FreeRDP window after it appears. It is valid only with `password_mode: empty`; it does not send keystrokes to an existing reused session or to other nodes.

Every RDP candidate is mapped to the graph edges traversed by its `access_route` and final display hop. The mapping exposes only candidate IDs and edge IDs. Read-only transport probes contribute the display hop's live graph state. At launch, every edge in a candidate path must be online; all surviving paths are measured concurrently, with direct paths ordered before relayed paths and probe completion order breaking ties. A FreeRDP authentication-only check then selects the first working path. TCP or SSH listener readiness alone is never treated as an authenticated RDP session.

`subnets` maps a stable ID to `name`, `members`, optional `parent`, and `evidence`. The dashboard draws an envelope around visible member computers and their collapsed ancestors. Every envelope keeps at least 40 layout pixels between its border and inside cards, child envelopes, outside cards, and sibling envelopes. The local controller is excluded from every subnet envelope. Routers and switches are not dashboard nodes. Represent known network boundaries with envelopes and directional computer-to-computer links. A campus envelope may contain a nested laboratory envelope.

Envelope corner radii follow the hierarchy: a leaf envelope uses the card radius plus the spacing value (currently 10 + 40 = 50 layout pixels); each enclosing envelope adds the spacing value again. For the current two layers, `laboratory` has a 50-pixel radius and `campus` has a 90-pixel radius.

Envelope bounds are derived from the corner-center rectangles of cards and child envelopes. Each envelope reserves a label band inside its corner-center rectangle. Envelope outlines use ordinary SVG rounded rectangles. Links and envelope outlines use non-scaling strokes, so zooming keeps their screen-space line widths fixed.

The layout uses deterministic four-direction local search to improve viewport occupancy. Circular links use less than 160 degrees of central angle and enter or leave cards within the specified clock-face tangent sectors. Reverse-direction arcs between the same cards share a center and are offset by 5 layout pixels. The dashboard recomputes placement when expansion or viewport size changes; reachability refreshes do not rerun layout.

A connection route may optionally specify `source_operating_system` and `target_operating_system`. When a dual-boot computer is expanded, these fields bind a route to the relevant OS card. If omitted, the dashboard uses only the currently active OS, when known. An inactive OS must not appear online.

Each authenticated management SSH route supports standard SSH. Windows routes also support desktop commands through the same-user interactive broker. The route's optional `ssh_session_mode` selects the default. A terminal request can override it with `mode: standard` or `mode: interactive`. A desktop request requires an active broker and must never silently fall back to ordinary SSH. Linux uses Bash.

For Windows nodes with an RDP profile, append one derived candidate per authenticated target SSH route unless an explicit candidate already uses that route. Forward to the target's loopback address on `desktop_port` (default 3389). Preserve explicit endpoints for jump hosts. The dashboard, status probes and launcher use the same candidate order. A route is a configured option until its operation succeeds. Probe-only routes do not grant access.

The local `/api/terminal/start` and `/api/rdp/connect` requests accept an optional `route` ID. Omitting it enables automatic path selection. RDP reuses an existing desktop window when present. A terminal session and an RDP window have independent lifetimes.

The dashboard derives OS nodes and display hierarchy from these records. It never serializes credentials, passwords, private keys, or connection secrets to HTTP. Check all changed references and expansion levels after an edit.
