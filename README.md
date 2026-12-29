# VoiceNation-Manhunt

World-management and playtime/proxy infrastructure for the VoiceNation Manhunt backend. Match gameplay, queues, and inventory items are intentionally not included.

The server's primary world should be configured as `waiting_lobby` (`level-name=waiting_lobby` in `server.properties`) and registered with this plugin's generator in `bukkit.yml`:

```yaml
worlds:
  waiting_lobby:
    generator: VoiceNation-Manhunt
```

`getDefaultWorldGenerator` supplies the void generator during the initial native world load. The plugin also reuses an already loaded `waiting_lobby`.
The plugin loads at `STARTUP`; world-manager initialization is deferred until the server has had a tick to load its native worlds, and database setup runs asynchronously.

The plugin provides:

- A generated `waiting_lobby` void world and an admin `/world` command for creating, listing, entering, saving the spawn of, and deleting worlds.
- A waiting-lobby-only protection system and `/interactable <x> <y> <z>` markers for explicitly permitted block/entity interactions.
- A fresh `manhunt_<id>`, `manhunt_<id>_nether`, and `manhunt_<id>_the_end` world generation at startup and on `/world resetgame`. Previous match-world folders are removed without restarting the server.
- `/world resetgame` clears online players' advancements, recipes, inventory, enderchest, XP, effects, and survival status; old match-world folders (including nested `advancements/` and `playerdata/`) are removed.
- MariaDB access through HikariCP and local playtime upserts to `vn_server_playtime` on join, quit, and every 60 seconds.
- Live network playtime placeholders, `PLAYTIME_REQUEST` / `PLAYTIME_RESPONSE` messaging with VoiceNation-Core, and a `BungeeCord` `Connect` helper.

Players are sent to the configured waiting-lobby spawn on join. The world commands require `voicenation.manhunt.admin`, which defaults to operators.

Configure database credentials in `config.yml` or override them with `VN_DB_USERNAME` / `VN_DB_PASSWORD`. Build with Java 25 and the Gradle wrapper:

```text
gradlew.bat clean build --no-daemon
```

Release deployment requires the `PELICAN_PLUGIN_DIR` and `PELICAN_SERVER_ID` repository variables and the `VPS_HOST`, `VPS_USER`, and `VPS_SSH_KEY` secrets. The uploaded artifact excludes `*-plain.jar`.
