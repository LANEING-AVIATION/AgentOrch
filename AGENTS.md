# AgentOrch node lifecycle

For Word requests, use `./java/run-dashboard.sh word NODE list` from this project root. NODE accepts a registered name, mnemonic or MAC. Use `find DOCUMENT`, `append DOCUMENT TEXT` or `replace DOCUMENT SEARCH TEXT` in place of `list`. Advanced commands include `inspect DOCUMENT`, `com DOCUMENT REQUEST.json`, `section DOCUMENT SECTION.json`, `sections DOCUMENT BATCH.json` and `pdf DOCUMENT OUTPUT.pdf`. Pass arguments separately. Use `--save` only when saving is requested. The controller handles authentication. The Windows user must have Word open in their desktop session. See [Office control](docs/office-control.md).

Use the project skills under `skills/` when working on a node's lifecycle:

- [Discover a node](skills/agentorch-discover-node/SKILL.md)
- [Register a node](skills/agentorch-register-node/SKILL.md)
- [Maintain a node](skills/agentorch-maintain-node/SKILL.md)
- [Retire a node](skills/agentorch-retire-node/SKILL.md)

Read [the topology schema](docs/topology-schema.md) before editing the private configuration. Do not copy credentials into this repository or send either private configuration file through the dashboard API. Treat a verified management path, an outbound path, and a physical network hop as separate facts.

Run automated GUI actions through the remote Windows AgentOrch Interactive runtime. The local RDP window is for human operation. Use the target session and window checks in [Windows interactive GUI automation](docs/interactive-gui.md).
