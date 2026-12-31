# Unified node access contract

Every executable node has a verified runtime platform of `windows` or `linux`; an unverified platform stays unset. A physical dual-boot computer keeps one MAC identity and an operating-system list. VM hosting, cluster membership, and subnet membership are relationships, not extra runtime types.

## Transport and ports

The controller owns management identities and chooses a verified path for each action. A direct LAN SSH or RDP listener needs no AgentOrch relay. For a node that can dial the VPS but cannot accept an inbound connection, its runtime registers a loopback-only reverse SSH listener on the VPS. The controller first authenticates to the VPS over its existing SSH ingress, then connects to the loopback listener; it never requires a new public VPS port. An RDP candidate can use a temporary controller-local SSH `-L` forward through an authorized route. The temporary local port is chosen by the operating system; the remote reverse-listener port is allocated from the private tunnel registry, checked for collisions and verified against the live VPS before cutover. The current registry is not a promise that another VPS process has not taken a port.

The common reverse runtime uses one parameter contract, with PowerShell on Windows and Bash on Linux. Its child SSH process is restarted by the script and its supervisor by the operating system. An SSH server that only accepts connections uses its native service manager. SFTP uses the authenticated SSH server and requires no separate public port. RDP pixels and controls use RDP over a direct or forwarded TCP path, not the SSH shell protocol itself.

A TCP listener, SSH banner or connection to a relay port is insufficient evidence of management access. The target SSH host key, account identity, authorized command execution and SFTP operation must be checked end to end. RDP must pass authentication and bind to the intended user/session. Public machines retain only restricted outbound identities; their management credentials remain on the controller.

## Windows interactive session boundary

A Windows SSH login launched by the OpenSSH service is a separate logon context and cannot be assumed to be the same interactive desktop session as RDP. Remote shell and file transfer can work through SSH today, but starting an application from that shell does not prove it appears in the RDP desktop. The required desktop bridge is a per-user, logged-on session broker with a narrowly scoped IPC endpoint, explicit session ID and account checks, controller authorization, bounded operations and audit evidence. It must be started in the actual interactive session; the SYSTEM relay and SSH service must not be treated as desktop brokers. No node is marked as having this capability until a GUI action is observed in the same session as the RDP client.

## Acceptance per node

1. Identify its Windows/Linux platform and active OS. Record unknown systems as unknown.
2. Verify direct and relay SSH candidates with pinned host key and target account; verify SFTP separately.
3. Verify child crash recovery, supervisor recovery and reboot recovery for any outbound relay.
4. For Windows, authenticate RDP over the selected route and record the actual session ID. A separate broker test must prove that a command requested through SSH is executed in that same interactive session.
5. Verify there is no unneeded public VPS listener and no duplicate loopback port.
