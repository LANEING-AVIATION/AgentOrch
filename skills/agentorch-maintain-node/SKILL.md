---
name: agentorch-maintain-node
description: Update AgentOrch node identity, routes, operating systems, topology, cluster membership, status evidence, or project dependencies.
---

# Maintain a node

1. Locate the node by any verified MAC alias or its stable network-device identifier. Read both private configuration files and the current project dependencies.
2. Recheck facts that may have changed: interface addresses, active OS, parent VM, management endpoint, tunnel direction, cluster role, and protocol reachability. Keep temporary probe results out of persistent connection configuration.
3. Make the smallest consistent update in the relevant file. Update `mac_index` with aliases; preserve old verified aliases unless evidence shows they belong to a different device. Change route targets and dependent topology links together. Do not infer reciprocal access from a one-way probe.
4. When moving a node between projects or clusters, update both memberships and validate that all references still resolve. An unreferenced node is idle, not automatically deleted.
5. Validate JSON and graph rendering at collapsed and expanded levels. Check all affected routes, including fallback paths and reverse tunnels, with end-to-end identity verification. Report any path that remains unknown or fails.

## Desktop shell and startup information

Register each installed Windows shell in `C:\ProgramData\AgentOrch\terminal-profiles` using the JSON templates in `runtime/windows/terminal-profiles`. Use a unique ID, kind `powershell` or `cmd`, and the verified absolute executable path. Set the route's `terminal_profile` to that ID or use `auto` for PowerShell 7 with a 5.1 fallback. Restart the supervised broker and test each profile in the active session. For Office deployment follow [Office control](../../docs/office-control.md).

- Check the active Windows version and PowerShell executables before choosing a shell. Prefer an installed, supported PowerShell 7 (`pwsh.exe`), including the standard `C:\Program Files\PowerShell\7\pwsh.exe` location. Fall back to the highest compatible Windows PowerShell on older systems; do not assume PowerShell 7 runs on Windows 7. Follow the current [Microsoft installation guidance](https://learn.microsoft.com/powershell/scripting/install/installing-powershell-on-windows) for an official signed MSI, and verify the publisher signature and `pwsh --version` after installation. Installing or locating PowerShell is a node maintenance action, not part of `agentorch add`.
- Provide `fastfetch` on each maintained node before enabling automatic terminal startup output. Install a package from a verified source, check its package hash or executable signature, and verify the command in the target SSH user's PATH and in the desktop broker's environment. A `neofetch` wrapper may be kept for older callers, but AgentOrch starts `fastfetch`. This installation is a maintenance action, not part of `agentorch add`.
- For an interactive SSH route, install the desktop broker under the same Windows identity and graphical logon session used by RDP. Verify its process session ID is nonzero and equals the RDP session ID, that SSH commands return output through the broker, and that no console window appears on the desktop. Only then set `ssh_session_mode: interactive`. Keep `standard` if the broker is missing or any end-to-end check fails.
