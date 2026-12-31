# AgentOrch

AgentOrch is a Java 21 controller for a private computer topology. The local dashboard shows live links and opens SSH terminals, Windows desktop commands and RDP sessions. The controller uses the registered SSH host keys and credentials. Browser requests carry only node and route identifiers.

## Start

Use a Linux controller with JDK 21, Node.js and npm, OpenSSH, iproute2, curl and util-linux. Install sshpass for password-based SSH and FreeRDP with X11 for remote desktops. The Java classpath includes the Jackson libraries under java/lib. The launcher builds the web assets if missing.

```sh
export AGENTORCH_AUTH_DIR="$HOME/.config/agentorch"
./java/run-dashboard.sh
```

Open http://localhost:8765. Set AGENTORCH_PORT to change the port. Keep the two private JSON files described in the [topology schema](docs/topology-schema.md) outside the checkout. For an empty topology, start with the two files in examples/empty and populate them using the schema.

## Controller commands

```sh
./java/run-dashboard.sh inventory
./java/run-dashboard.sh word NODE list
./java/run-dashboard.sh word NODE find document.docx
```

See [Office control](docs/office-control.md), [interactive Windows automation](docs/interactive-gui.md) and [relay configuration](docs/ssh-runtime.md).

The Java release includes the dashboard, inventory, SSH, RDP and basic Word operations. The earlier Python snapshot is in commit dc999bb. Its numbered lifecycle menu, enrollment, WSL shell, profile compiler and advanced Word CLI have yet to be ported. The dashboard uses React and browser JavaScript. The node runtime uses native Windows and Linux scripts.

## Checks

```sh
npm --prefix dashboard ci
npm --prefix dashboard run build
node dashboard/layout.test.cjs
./java/run-dashboard.sh inventory
```
