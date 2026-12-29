# VoiceNation-Manhunt

Infrastructure-only plugin for the VoiceNation Manhunt backend. Gameplay and world-management features are intentionally absent so they can be rebuilt in separate steps.

The plugin currently provides:

- MariaDB access through HikariCP, configured in `config.yml` and overridable with `VN_DB_USERNAME` / `VN_DB_PASSWORD`.
- Local playtime upserts to `vn_server_playtime` on join, quit, and every 60 seconds.
- Live network playtime placeholders using a RAM cache for other backends and the current server's live playtime statistic.
- `PLAYTIME_REQUEST` / `PLAYTIME_RESPONSE` messaging with VoiceNation-Core.
- A `BungeeCord` `Connect` helper targeting the configured `hub-server`.

There are no gameplay commands. Starting, joining, or leaving does not teleport players, alter inventories, or create/delete worlds.

Build with Java 25 and the Gradle wrapper:

```text
gradlew.bat clean build --no-daemon
```

Release deployment requires the `PELICAN_PLUGIN_DIR` and `PELICAN_SERVER_ID` repository variables and the `VPS_HOST`, `VPS_USER`, and `VPS_SSH_KEY` secrets. The uploaded artifact excludes `*-plain.jar`.
