# VoiceNation-Manhunt 1.0.2

Infrastructure-only Purpur plugin, built with Java 25 and Gradle Kotlin DSL. Gameplay and world-management systems are intentionally not included.

## Components

| Class | Responsibility |
|---|---|
| `VoiceNationManhunt` | Plugin lifecycle, 60-second playtime sync, join/quit persistence, VoiceNation-Core messages and the Velocity Connect helper. |
| `DatabaseManager` | HikariCP/MariaDB connection, playtime upserts and asynchronous other-backend playtime queries. |
| `PlaytimeCache` | Refreshes online players' other-backend playtime on join and every 60 seconds; adds current local playtime at read time. |
| `ManhuntExpansion` | PlaceholderAPI `voicenation` expansion for network playtime. |
| `TabHook` | Optional TAB playtime placeholders. |

No commands or permissions are registered. Startup, join, and quit do not teleport players, modify inventories, or create/delete worlds.

## Playtime and database

Join, quit, and the 60-second task write the player's local playtime to `vn_server_playtime` using an upsert that keeps the greater value. `%voicenation_playtime%` and `%voicenation_playtime_seconds%` read an in-memory sum of the other servers' rows and add `Statistic.PLAY_ONE_MINUTE / 20` from the current backend. Other-server rows are queried asynchronously on join and once per 60 seconds.

The shared `vn_players` table is expected to exist. Startup ensures its legacy total-playtime column and `vn_server_playtime` exist, then migrates positive legacy totals into a `lobby` row only when no server rows exist.

Database settings are read from `config.yml`; `VN_DB_USERNAME` and `VN_DB_PASSWORD` override the configured credentials. `server-name` must match this backend's Velocity name.

## Plugin messaging

`voicenation:main` uses `writeUTF(action)`, `writeInt(argCount)`, then the declared UTF arguments. `PLAYTIME_REQUEST` has `requestId`, `targetUuid`; the response echoes both and adds non-negative `playtimeSeconds`. The request is answered only while the target is online.

The `connectToHub(Player)` helper sends `Connect` and the configured `hub-server` as two UTF fields over the outgoing `BungeeCord` channel.
