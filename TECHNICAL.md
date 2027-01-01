# VoiceNation-Manhunt 1.12.3

World-management and infrastructure plugin for Purpur, built with Java 25 and Gradle Kotlin DSL. It contains no match gameplay, queue, role-selection, or inventory-item logic.

## Components

| Class | Responsibility |
|---|---|
| `VoiceNationManhunt` | STARTUP plugin lifecycle, playtime sync, Core status heartbeat, match watchdog, Velocity Connect, and `/world` registration. |
| `VoidChunkGenerator` | Empty chunk generator with all vanilla generation stages disabled. |
| `WorldManager` | `waiting_lobby`, unique match-world generations, startup cleanup, safe teleport locations, portal routing, and asynchronous world-folder deletion. |
| `WorldCommand` | Permission-protected `/world` create, tp, list, setspawn, resetgame, and delete subcommands with tab completion. |
| `WaitingLobbyProtectionListener` | Build/interact protection, player safety, and void recovery restricted to `waiting_lobby`. |
| `InteractableCommand` | Creates/removes exact-block `interactable` markers in `waiting_lobby`. |
| `DatabaseManager` | HikariCP/MariaDB connection, playtime upserts, and asynchronous other-backend playtime queries. |
| `PlaytimeCache` | Refreshes online players' other-backend playtime on join and every 60 seconds; adds the current backend's live statistic when read. |
| `MatchManager` | Match state, reconnect grace sessions, round lifecycle, and emergency recovery to `WAITING`. |
| `LobbyQueueManager` | Lobby queue, party reservation, and clearing stale state during emergency recovery. |
| `GuiTitleBuilder` | MiniMessage fallback titles, optional custom GUI font glyphs, Bedrock fallback, and item Custom Model Data. |
| `ManhuntExpansion` | PlaceholderAPI `voicenation` expansion for network playtime and scoreboard defaults. |
| `TabHook` | Optional local TAB API placeholders, isolated behind a class-presence check; TAB-Bridge uses PlaceholderAPI expansion placeholders. |

Players are sent to the configured waiting-lobby spawn on join after any pending progress reset; the lobby hotbar is restored one tick after teleport. Join/quit also synchronize playtime. World creation, deletion, manual teleportation, and match resets otherwise occur only through `/world`.

## World lifecycle

Configure `level-name=waiting_lobby` in `server.properties` and `worlds.waiting_lobby.generator: VoiceNation-Manhunt` in `bukkit.yml` so Purpur invokes `getDefaultWorldGenerator` before the native main world is first generated. The plugin reuses that loaded `waiting_lobby`; if block `0,63,0` is empty, it builds the 5×5 quartz platform at `y=63` and sets the default spawn to `(0.5, 64.0, 0.5)`. The configurable void-recovery boundary is `void-y-threshold` (default `-64.0`). The plugin disables daylight, weather, mob, fire, and advancement rules.

Waiting-lobby protection applies only when the world name is `waiting_lobby`. Players are protected from block/entity changes, damage, hunger, drops, pickups, creature spawns, and weather changes; creative players with `voicenation.manhunt.admin` or `voicenation.lobby.build` can build. Interactions and mounting can also be explicitly enabled by an `interactable` marker in the exact target block. Players entering the lobby are set to Adventure with full health and hunger, except permitted admins already in Creative or Spectator.

The legacy `world`, `world_nether`, and `world_the_end` names plus `waiting_lobby_nether` and `waiting_lobby_the_end` are hidden from `/world list`, `/world tp`, and their tab completions. The latter pair are unloaded at startup and their nested dimension folders are removed; empty, unloaded legacy folders are also removed while non-empty or loaded legacy folders are left untouched.

Before creating the first match world, loaded stale `manhunt_*` worlds are unloaded and old matching folders are deleted. Each generation uses a unique timestamp-based ID and a shared new seed for `manhunt_<id>` (NORMAL), `manhunt_<id>_nether` (NETHER), and `manhunt_<id>_the_end` (THE_END). Match participant UUIDs are persisted in `plugins/VoiceNation-Manhunt/pending-resets.yml`; a UUID is removed only after `resetPlayerProgress` completes, so a restart during a match still resets participants when they next join. `/world resetgame` resets every online player's advancements, discovered recipes, inventory, enderchest, XP, effects, fire, health, hunger, saturation, exhaustion, and fall distance; it then moves players from the current three worlds to the saved waiting-lobby spawn, unloads those worlds, starts folder deletion asynchronously, and creates the next generation on the main thread. Recursive deletion also removes nested `advancements/` and `playerdata/` directories from the old match worlds. Nether and End portal events are routed within the active generation.

`/world delete` protects `world`, `world_nether`, `world_the_end`, `waiting_lobby`, the configured waiting-lobby spawn world, and the active match worlds. World names are restricted to ASCII letters, digits, underscores, and hyphens.

`/interactable <x> <y> <z>` creates a tagged marker at the exact 3D block center; coordinates accept absolute values or `~` offsets. `/interactable remove` removes nearby markers. Both forms are restricted to `waiting_lobby` and require `voicenation.manhunt.admin`.

`waiting-lobby-spawn` stores `world`, `x`, `y`, `z`, `yaw`, and `pitch`. `/world setspawn` saves the player's exact location and updates that world's block spawn.
Created void-world names are persisted in `void-worlds` so `/world tp` reloads them with `VoidChunkGenerator` after a restart.

## Playtime and database

Join, quit, and the 60-second task write local playtime to `vn_server_playtime` with an upsert that keeps the greater value. `%voicenation_playtime%` and `%voicenation_playtime_seconds%` read an in-memory sum of other backend rows and use the greater of `Statistic.PLAY_ONE_MINUTE / 20` and the saved local DB row as their baseline. They also accumulate statistic increases from the last sample, so a previously reset statistic cannot pin the displayed value at the DB baseline. DB values are queried asynchronously on join and once every 60 seconds; the local DB baseline is also refreshed after player progress resets. `WorldManager.resetPlayerProgress()` preserves `PLAY_ONE_MINUTE`, `TOTAL_WORLD_TIME`, and `TIME_SINCE_REST`.

Manhunt status (`state`, online player count, capacity, party lock, and allowed party UUIDs) is published to Core when it changes and every 3 seconds. Core discovers `manhunt-*` backends dynamically and routes only to live, recently-heartbeating open lobbies with enough capacity, reserving slots for an online party leader's group while connections are in flight.

On restart, `MatchManager` and `LobbyQueueManager` start in `WAITING` with no in-memory reconnect sessions or party reservation, and `WorldManager.initialize()` unloads and removes stale match worlds before generating a clean world set. If the last player leaves during a round, Manhunt reports an unlocked `WAITING` status immediately and recovers on the next tick, cancelling round/reconnect tasks and running the regular world reset. During recovery, Core sees `WAITING` with party access unlocked, while match-state heartbeats remain suppressed until cleanup completes. A 5-second watchdog performs the same recovery when a server is empty, an active round has no online runner or hunter, or the state exceeds its 3-minute (`WAITING_FOR_RUNNER`, `ENDING`) or 4-hour (`INGAME`, `PAUSED`) limit. `WAITING` and `STARTING` are joinable whenever capacity permits, except for players outside a fresh private-party reservation; routing failure messages are English.

GUI inventory titles are built by `GuiTitleBuilder` and configured in this plugin's `gui-textures.yml`, which contains only the nine Manhunt menus. All custom textures default to disabled, preserving the original MiniMessage titles; Bedrock UUIDs also use those titles. VoiceNation-Lobby maintains its own Lobby-only texture configuration. The pack template and build steps are documented in `Anleitungen/Admin & Technik/VoiceNation – Custom-GUI-Texturepack.md`.

The Manhunt TAB integration registers placeholders only; it does not send header/footer changes or create sorting teams. A departing player's `%voicenation_manhunt_role_order%` is immediately reset to `0`, including while reconnect grace retains their match role. On the proxy, a Manhunt-to-lobby switch resets that placeholder cache and re-evaluates TAB layouts for all players on the destination server after 250 ms and 750 ms; delayed refreshes are guarded against subsequent server changes.

The shared `vn_players` table is expected to exist. Startup ensures its legacy total-playtime column and `vn_server_playtime` exist, then migrates positive legacy totals into a `lobby` row only when no server rows exist. Database settings are read from `config.yml`; `VN_DB_USERNAME` and `VN_DB_PASSWORD` override the configured credentials. `server-name` must match this backend's Velocity name.

## Placeholders

PlaceholderAPI and TAB-Bridge expose `%voicenation_playtime%` and `%voicenation_playtime_seconds%` from the live network-playtime cache. Registration is retried one tick after startup and on the corresponding plugin-enable event. The placeholders include `%voicenation_manhunt_role_order%` (`1` runner, `2` hunter, `3` spectator, `4` waiting/lobby, `0` after leaving the server) and `%voicenation_manhunt_tab_prefix%` (role badge only while a match is active). Reconnect grace is limited by `reconnect.max-rejoins-per-match` (default `3`) and `reconnect.cooldown-seconds` (default `300`); a player who exceeds either rule forfeits their active team slot immediately. Config upgrades merge these defaults into existing `config.yml` files. Reconnect grace prevents the 5-second watchdog from treating a temporarily disconnected runner or hunter as a missing team; when that grace expires, the reconnect expiry handler ends the round normally. The four scoreboard placeholders retain their pre-match defaults: `%voicenation_manhunt_role%` (`<yellow>Waiting</yellow>` in PlaceholderAPI, `&eWaiting` in TAB), `%voicenation_manhunt_time%` (`00:00`), `%voicenation_manhunt_alive%` (`0v0`), and `%voicenation_manhunt_state%` (`Waiting`).

Join, leave, and death announcements use the player's LuckPerms prefix and its last MiniMessage or legacy color; names fall back to gray when no prefix is available.

## Plugin messaging and commands

`voicenation:main` uses `writeUTF(action)`, `writeInt(argCount)`, then the declared UTF arguments. `PLAYTIME_REQUEST` has `requestId`, `targetUuid`; the response echoes both and adds non-negative `playtimeSeconds`. The request is answered only while the target is online. `connectToHub(Player)` sends `Connect` and the configured `hub-server` as two UTF fields over the outgoing `BungeeCord` channel.

`/world` requires `voicenation.manhunt.admin` (default: `op`):

| Command | Behavior |
|---|---|
| `/world create <worldName> <void\|normal>` | Create or load a void or normal world and teleport the caller to a safe spawn. |
| `/world tp <worldName>` | Load a saved world if needed and teleport the caller to a safe spawn. |
| `/world list` | List loaded worlds with generator type, player count, and clickable teleport buttons. |
| `/world setspawn` | Save the caller's exact position as `waiting-lobby-spawn`. |
| `/world resetgame` | Reset online player progress and replace the active match-world generation without a server restart. |
| `/world delete <worldName>` | Unload a temporary world and delete its folder asynchronously. |

`/manhunt reload` uses the same `voicenation.manhunt.admin` permission. It reloads `config.yml` and `gui-textures.yml` without restarting the server; a missing default file is recreated before loading. New GUI texture settings apply the next time a menu is opened. The Core proxy currently has no reload command or GUI-title consumer.
