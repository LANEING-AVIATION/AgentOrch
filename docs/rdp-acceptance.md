# Generic RDP acceptance

This checklist applies to every Windows node profile; machine addresses and credentials stay in the private configuration.

| Requirement | Current evidence |
| --- | --- |
| Controller-owned direct-display FreeRDP at 1600×1024, without local title bar or smart sizing | Implemented. A live legacy Windows session showed a 1600×1024 window and `_MOTIF_WM_HINTS` disabling decorations. |
| Per-host graphics and security profile | Implemented for modern GFX and legacy 24-bit/RDP security. Further hosts require their own compatibility check. |
| Ordered direct/SSH-forward routes with pinned SSH host keys | Implemented. The launcher now requires FreeRDP `/auth-only` success for each chosen candidate; a local SSH listener or open TCP port alone is insufficient. |
| Passwords outside process arguments, private profiles outside dashboard API | Implemented and tested. Passwords use standard input or a desktop prompt. |
| Certificate checking | TOFU default, with optional fingerprint pin. Verified fingerprints have not been enrolled for every Windows profile; a temporary local port may produce a new TOFU entry. |
| One bounded local client per node | Implemented: repeated clicks reuse an active process; default lease is 12 hours. |
| Cleanup of temporary SSH forward | Implemented when the client exits. |
| Node-specific preparation through a reusable named action | Implemented for an optional Windows display-idle setting. |
| Automatic client reconnect after a transient RDP disconnect | Pending. A new click selects a route again; continuous reconnect currently belongs only to legacy site-specific keepers. |
| Authenticated RDP login, window content, application readiness, and GUI control lease | Pending per-host acceptance. A successful launch response confirms only process creation. |

Do not mark a machine's GUI session verified from an open TCP port, SSH forwarding listener, or FreeRDP PID alone.
