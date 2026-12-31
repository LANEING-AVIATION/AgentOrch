# AgentOrch

AgentOrch lets people and AI agents connect to a remote computer cluster and operate command-line or interactive GUI sessions from one machine. Use ordinary SSH commands. AgentOrch selects a working route and handles the jumps and tunnels for you.

![AgentOrch live cluster dashboard](docs/images/dashboard.png)

## Quick start

Copy the [demo topology](examples/demo/) to a private directory. Replace the example endpoints, accounts, key paths and empty host-key lists with your own verified settings. Only entries in `ssh_allowlist` use AgentOrch.

```sh
export AGENTORCH_AUTH_DIR="$HOME/.config/agentorch"
./agentorch install-ssh
./agentorch reachable
ssh dev@worker
```

The example worker can be reached directly or through a relay and a cluster manager. OpenSSH handles the final login. Other hosts keep their usual SSH configuration. Run `./agentorch uninstall-ssh` to remove the integration.

Start the [live dashboard](http://localhost:8765) with `./java/run-dashboard.sh`. Open a node to use its terminal or connect to its Windows desktop.

## What to expect

- **Display** · Windows RDP uses a 1600×1024 desktop and supports GFX. Image quality and responsiveness depend on the host and network.
- **Latency** · Candidate routes are checked before connecting. SSH setup and the first RDP frame can take longer over a relay. Once connected, interactive traffic flows through the selected route.
- **Security** · Exact user and host allowlists, pinned SSH host keys and controller-held credentials. Node traffic goes through registered endpoints.
- **Recovery** · Connections can try a different registered route when a candidate fails. Native relay supervisors restart failed tunnels. Reconnect an interrupted session to select a route again.

## Prerequisites

- **Controller** · Linux, Java 21, OpenSSH and a private [topology](docs/topology-schema.md). Use Node.js and npm to build the dashboard, FreeRDP for RDP and CodexNV for agent-driven GUI automation.
- **Nodes** · OpenSSH and Bash on Linux or PowerShell on Windows. The [Windows interactive runtime](docs/interactive-gui.md) runs desktop commands in the logged-in user's session. Nodes need neither Java nor Python.

[Node management](docs/management.md) · [Relay runtime](docs/ssh-runtime.md) · [Office control](docs/office-control.md)
