# VoiceNation-Manhunt 1.5.1

World-management and infrastructure plugin for Purpur, built with Java 25 and Gradle Kotlin DSL. It contains no match gameplay, queue, role-selection, or inventory-item logic.

## Components

| Class | Responsibility |
|---|---|
| `VoiceNationManhunt` | Plugin lifecycle, playtime sync, Core messaging, Velocity Connect, and `/world` registration. |
| `VoidChunkGenerator` | Empty chunk generator with all vanilla generation stages disabled. |
| `WorldManager` | `waiting_lobby`, unique match-world generations, startup cleanup, safe teleport locations, portal routing, and asynchronous world-folder deletion. |
| `WorldCommand` | Permission-protected `/world` create, tp, list, setspawn, resetgame, and delete subcommands with tab completion. |
| `DatabaseManager` | HikariCP/MariaDB connection, playtime upserts, and asynchronous other-backend playtime queries. |
| `PlaytimeCache` | Refreshes online players' other-backend playtime on join and every 60 seconds; adds the current backend's live statistic when read. |
| `ManhuntExpansion` | PlaceholderAPI `voicenation` expansion for network playtime. |
| `TabHook` | Optional TAB playtime placeholders. |

No player is teleported automatically on join. Join/quit only synchronize playtime. World creation, deletion, teleportation, and match resets occur only through `/world`.

## World lifecycle

At startup the plugin loads `waiting_lobby` as a flat void world. If block `0,64,0` is empty, it builds the 5×5 quartz platform and initializes the waiting-world spawn; void worlds use disabled daylight, weather, mob, fire, and advancement rules.

Before creating the first match world, loaded stale `manhunt_*` worlds are unloaded and old matching folders are deleted. Each generation uses a unique timestamp-based ID and a shared new seed for `manhunt_<id>` (NORMAL), `manhunt_<id>_nether` (NETHER), and `manhunt_<id>_the_end` (THE_END). `/world resetgame` moves players from the current three worlds to the saved waiting-lobby spawn, unloads those worlds, starts folder deletion asynchronously, and creates the next generation on the main thread. Nether and End portal events are routed within the active generation.

`/world delete` protects `world`, `world_nether`, `world_the_end`, `waiting_lobby`, the configured waiting-lobby spawn world, and the active match worlds. World names are restricted to ASCII letters, digits, underscores, and hyphens.

`waiting-lobby-spawn` stores `world`, `x`, `y`, `z`, `yaw`, and `pitch`. `/world setspawn` saves the player's exact location and updates that world's block spawn.
Created void-world names are persisted in `void-worlds` so `/world tp` reloads them with `VoidChunkGenerator` after a restart.

## Playtime and database

Join, quit, and the 60-second task write local playtime to `vn_server_playtime` with an upsert that keeps the greater value. `%voicenation_playtime%` and `%voicenation_playtime_seconds%` read an in-memory sum of other backend rows and add `Statistic.PLAY_ONE_MINUTE / 20` from the current backend. Other-backend rows are queried asynchronously on join and once every 60 seconds.

The shared `vn_players` table is expected to exist. Startup ensures its legacy total-playtime column and `vn_server_playtime` exist, then migrates positive legacy totals into a `lobby` row only when no server rows exist. Database settings are read from `config.yml`; `VN_DB_USERNAME` and `VN_DB_PASSWORD` override the configured credentials. `server-name` must match this backend's Velocity name.

## Placeholders

PlaceholderAPI and TAB expose `%voicenation_playtime%` and `%voicenation_playtime_seconds%` from the live network-playtime cache. The four scoreboard placeholders are registered with pre-match defaults: `%voicenation_manhunt_role%` (`<yellow>Waiting</yellow>` in PlaceholderAPI, `&eWaiting` in TAB), `%voicenation_manhunt_time%` (`00:00`), `%voicenation_manhunt_alive%` (`0v0`), and `%voicenation_manhunt_state%` (`Waiting`).

## Plugin messaging and commands

`voicenation:main` uses `writeUTF(action)`, `writeInt(argCount)`, then the declared UTF arguments. `PLAYTIME_REQUEST` has `requestId`, `targetUuid`; the response echoes both and adds non-negative `playtimeSeconds`. The request is answered only while the target is online. `connectToHub(Player)` sends `Connect` and the configured `hub-server` as two UTF fields over the outgoing `BungeeCord` channel.

`/world` requires `voicenation.manhunt.admin` (default: `op`):

| Command | Behavior |
|---|---|
| `/world create <worldName> <void\|normal>` | Create or load a void or normal world and teleport the caller to a safe spawn. |
| `/world tp <worldName>` | Load a saved world if needed and teleport the caller to a safe spawn. |
| `/world list` | List loaded worlds with generator type, player count, and clickable teleport buttons. |
| `/world setspawn` | Save the caller's exact position as `waiting-lobby-spawn`. |
| `/world resetgame` | Replace the active match-world generation without a server restart. |
| `/world delete <worldName>` | Unload a temporary world and delete its folder asynchronously. |
