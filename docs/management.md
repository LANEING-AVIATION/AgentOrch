# Controller commands

Run these commands from the checkout. The controller reads the two JSON files in `AGENTORCH_AUTH_DIR`.

| Command | Purpose |
| --- | --- |
| `./agentorch manage` | Open the numbered editor for nodes, relationships, routes and credentials |
| `./agentorch add SOURCE_MAC TARGET_IP` | Authenticate a target through the selected source and verify its identity before saving |
| `./agentorch validate` | Check references, MAC aliases and topology |
| `./agentorch inventory` | List registered nodes |
| `./agentorch reachable` | List allowlisted SSH logins that passed the current authentication probe |
| `./agentorch install-ssh` | Install the OpenSSH configuration fragment for the current allowlist |
| `./agentorch uninstall-ssh` | Remove the fragment and its include |
| `./agentorch wsl NODE_ID` | Open the registered WSL 2 guest through its Windows host |
| `./agentorch profile INPUT.json OUTPUT.profile` | Compile a relay profile for native node scripts |
| `./agentorch word NODE list` | List open Word documents on a registered Windows node |
| `./agentorch word NODE inspect DOCUMENT` | Inspect a document or use the [advanced Word commands](office-control.md#native-word-automation) for COM, sections and PDF |

The [demo](../examples/demo/) uses documentation-only IP addresses and empty host-key lists. Copy the two files outside the repository and populate the relevant keys, endpoints and credentials before connecting. Password-based probes use controller-side sshpass. For an ordinary `ssh user@host` connection, OpenSSH performs the final login and prompts for a password when needed. The proxy never sends target credentials to the jump host.

For each allowlisted login, configure all candidate routes with the same target host-key record. Use `probe.proxy_route` to chain explicit hops and `probe.proxy_endpoint` to override the address dialed by the previous hop. Regenerate the SSH fragment after changing aliases, identities or host keys. Route health is checked at connection time.
