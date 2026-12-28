# VoiceNation-Manhunt

Crossplay Manhunt for Purpur 26.3, built with Java 25 and Gradle Kotlin DSL.

See [TECHNICAL.md](TECHNICAL.md) for packages, commands, placeholders, database schema, messaging, configuration, world reset, and deployment behavior.

The plugin stores local server playtime in the shared MariaDB table `vn_server_playtime`; network playtime placeholders sum all server rows. Legacy `vn_players.total_playtime_seconds` values are migrated to a `lobby` row only when no server rows exist.

Configure database credentials with `VN_DB_USERNAME` and `VN_DB_PASSWORD` where possible. Set the repository variables `PELICAN_PLUGIN_DIR` and `PELICAN_SERVER_ID` and the organization secrets `VPS_HOST`, `VPS_USER`, and `VPS_SSH_KEY` to enable release deployment. The backend must be registered with Velocity under the configured `server-name`; `hub-server` is the Velocity lobby destination.

`PARTY_RESERVE_PRIVATE` follows the wire format documented in the workspace `PROTOCOL.md`.
