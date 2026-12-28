# VoiceNation-Manhunt 1.0.0 – technische Übersicht

Java 25, Gradle Kotlin DSL, Purpur API 26.3. Das Plugin nutzt MariaDB/HikariCP, PlaceholderAPI und optional TAB. Die Netzwerkspielzeit-Änderungen beziehen sich auf Core 1.3.5 und Lobby 1.4.8. Die unten aufgeführten Plugin-Messaging-Actions entsprechen dem Workspace-Vertrag in `../PROTOCOL.md`.

## Java-Pakete und Klassen

| Paket | Klasse | Aufgabe |
|---|---|---|
| `com.voicenation.manhunt` | `VoiceNationManhunt` | Plugin-Lifecycle, Konfiguration, Messaging-Registrierung, PAPI/TAB-Setup, Playtime-Sync, Velocity-Verbindung und Shutdown-Weltbereinigung. |
| | `GameManager` | Zustandsautomat, Countdown, Rollen, Rundenstart/-ende, GUIs, Tracker, Party-Reservierung und Spiellogik. |
| | `GameListener` | Join/Quit/Respawn, Playtime-Aufzeichnung, Schutzregeln, Interaktionen, GUIs, Portale und Enderdrachen-Tod. |
| | `GameState` | `WAITING`, `STARTING`, `HEADSTART`, `INGAME`, `ENDING`. |
| | `PlayerRole` | `WAITING`, `SPEEDRUNNER`, `HUNTER`, `SPECTATOR`. |
| | `RolePreference` | `SPEEDRUNNER`, `HUNTER`, `RANDOM`; SPEEDRUNNER-Wünsche bilden bei vorhandenen Kandidaten den Runner-Pool. |
| | `ManhuntGuiHolder` | Kennzeichnet Rollen- und Spectator-Inventare als `ROLE` oder `SPECTATOR`. |
| | `Text` | VoiceNation-MiniMessage-Präfix, Component-Erzeugung und Tag-Escaping. |
| | `VoidChunkGenerator` | Erzeugt leere Chunkdaten für Void-Welten. |
| | `VoidWorldManager` | Lädt `waiting_lobby`, setzt Plattform/Regeln/Spawn und erstellt weitere Void-Welten. |
| `com.voicenation.manhunt.commands` | `VoidWorldCommand` | `/voidworld`-Executor und Tab-Completer. |
| `com.voicenation.manhunt.database` | `DatabaseManager` | MariaDB-Schema, Playtime-Upserts/-Summen und Manhunt-Siegerstatistik. |
| `com.voicenation.manhunt.expansions` | `ManhuntExpansion` | PlaceholderAPI-Expansion `voicenation`. |
| `com.voicenation.manhunt.integrations` | `TabHook` | Registriert und deregistriert die sechs Manhunt-TAB-Player-Placeholders. |

## Befehle und Berechtigungen

| Befehl | Subcommand | Verhalten |
|---|---|---|
| `/voidworld` | `create <weltName>` | Neue Void-Welt mit Generator und Quarzplattform erzeugen; Admin hineinteleportieren. |
| `/voidworld` | `tp <weltName>` | In eine geladene Welt teleportieren. |
| `/voidworld` | `setspawn` | Aktuelle Welt, Position, Yaw und Pitch als `waiting-lobby`-Spawn speichern. |

Es gibt keine Aliase und keine weiteren registrierten Befehle. Die einzige LuckPerms-kompatible Bukkit-Permission ist `voicenation.manhunt.admin` (`default: op`): Sie schützt `/voidworld` und erlaubt Creative-Admins die Wartewelt-Bau-/Schutz-Ausnahme. Es gibt keine LuckPerms-API-Integration oder zusätzlichen Permission-Nodes.

## PlaceholderAPI und TAB

Die PlaceholderAPI-Expansion hat `identifier = voicenation`; TAB registriert die unten genannten Werte ebenfalls als Player-Placeholders.

| Exakte Syntax | Rückgabe |
|---|---|
| `%voicenation_playtime%` | Netzwerkweite Sekunden-Summe als `Hh Mm`, z. B. `12h 34m`. |
| `%voicenation_playtime_seconds%` | Netzwerkweite Sekunden-Summe als nichtnegative Dezimalzahl. |
| `%voicenation_manhunt_role%` | MiniMessage: `<green>Speedrunner</green>`, `<red>Hunter</red>`, `<gray>Spectator</gray>` oder `<yellow>Waiting</yellow>`. |
| `%voicenation_manhunt_time%` | `WAITING`/`STARTING`: `00:00`; `HEADSTART`: verbleibender Countdown; danach seit Rundenstart verstrichene Zeit. Format `MM:SS`, ab einer Stunde `HH:MM:SS`. Die Laufzeit enthält den Headstart. |
| `%voicenation_manhunt_alive%` | In `WAITING`/`STARTING`: `N players`; sonst `1vN` (Speedrunner online ja/nein, lebende Hunter). |
| `%voicenation_manhunt_state%` | Exakt `Waiting`, `Starting`, `Headstart`, `Ingame` oder `Ending`. |

Playtime-Platzhalter lesen aus einem asynchron aktualisierten Cache; ein erster Abruf kann bis zum DB-Read `0` liefern. Die Lobby-Expansion in `VoiceNation-Lobby` (`identifier = voicenation`) stellt zusätzlich bereit:

| Exakte Syntax | Rückgabe |
|---|---|
| `%voicenation_playtime%` | Netzwerkweite Summe als `Hh Mm`. |
| `%voicenation_playtime_seconds%` | Netzwerkweite Summe als Dezimalzahl. |
| `%voicenation_lb_playtime_<1-10>%` | Rangzeile `#Rang Spieler ┃ Hh Mm` mit MiniMessage-Farben; leere Ränge liefern `<dark_gray>#Rang ---</dark_gray>`. |
| `%voicenation_lb_<gamemode>_<1-10>%` | `<#FF55FF>#Rang</#FF55FF> <white>escaped Spielername</white> <dark_gray>┃</dark_gray> <gray>score</gray>`; fehlende Plätze: `<dark_gray>#Rang ---</dark_gray>`. `score` ist numerisch. |
| `%voicenation_online_total%` | Proxy-weite Spielerzahl als Dezimalzahl. |
| `%voicenation_online_<server>%` | Spielerzahl dieses Backends als Dezimalzahl. |
| `%voicenation_online_group_<prefix>%` | Summe der Backend-Spielerzahlen für Server, deren Name mit `<prefix>` beginnt. |

Lobby-TAB registriert explizit `%voicenation_playtime%`, `%voicenation_playtime_seconds%` und `%voicenation_lb_playtime_1%` bis `%voicenation_lb_playtime_10%`. Die vollständigen, unveränderten Core-TAB-Placeholders sind:

| Exakte Syntax | Rückgabe |
|---|---|
| `%voicenation_friends_online%`, `%voicenation_friends_total%` | Anzahl als Dezimalzahl. |
| `%voicenation_friend_1%` bis `%voicenation_friend_18%` | Online-Freund als MiniMessage-Präfix + Name + `(Server)`; wenn keiner online ist, Slot 1=`§7No friends online`, weitere Slots leer. |
| `%voicenation_friend_name_1%` bis `%voicenation_friend_name_18%` | Name des entsprechenden Online-Freundes oder leer. |
| `%voicenation_party_count%`, `%voicenation_party_max%` | Partygröße bzw. maximale Größe als Dezimalzahl. |
| `%voicenation_party_status%` | `§d<größe>/<maximum>` oder `§7None`. |

Core bietet keine PlaceholderAPI-Expansion und keine Playtime-TAB-Placeholders.

## MariaDB-Tabellen im Funktionsumfang

Alle drei Tabellen liegen im gemeinsamen Schema. `vn_players` wird von Core bereitgestellt; Lobby/Manhunt stellen sicher, dass Playtime-/Leaderboard-Schema vorhanden ist.

| Tabelle | Verwendete Spalten | Zweck |
|---|---|---|
| `vn_server_playtime` | `uuid VARCHAR(36)`, `server_name VARCHAR(32)`, `seconds BIGINT`; Primärschlüssel `(uuid, server_name)` | Eigener kumulierter Wert pro Spieler und Backend. Join/Quit/5-Minuten-Sync in Lobby und Manhunt schreiben mit `GREATEST(seconds, VALUES(seconds))`, damit verspätete Writes die Zeit nicht zurücksetzen. Core ergänzt bei `PLAYTIME_REQUEST` den Backend-Wert. |
| `vn_players` | `uuid VARCHAR(36) PRIMARY KEY`, `username VARCHAR(32) NOT NULL`, `is_bedrock BOOLEAN NOT NULL DEFAULT FALSE`, `last_seen BIGINT NOT NULL`, `total_playtime_seconds BIGINT NOT NULL DEFAULT 0` | Bestehender Spieler-Cache. `total_playtime_seconds` wird aus allen `vn_server_playtime.seconds` aktualisiert; Leser der Netzwerkspielzeit summieren die Serverzeilen direkt. Bedrock wird über den führenden Punkt im Namen erkannt. |
| `vn_leaderboard_stats` | `gamemode VARCHAR(32) NOT NULL`, `uuid VARCHAR(36) NOT NULL`, `username VARCHAR(32) NOT NULL`, `score BIGINT NOT NULL DEFAULT 0`; Primärschlüssel `(gamemode, uuid)` | Siegerstatistik. Manhunt schreibt `gamemode='manhunt'`, erhöht `score` per Upsert um eins und aktualisiert den Namen. |

Beim Start migrieren Core, Lobby und Manhunt einen historischen positiven `vn_players.total_playtime_seconds`-Wert als `server_name='lobby'`, aber nur, wenn für diese UUID noch keine Serverzeile existiert (`INSERT IGNORE`). Core `/playtime` nutzt online den Backend-Request und offline `SUM(seconds)`; Lobby-/Manhunt-Playtime-Platzhalter verwenden ebenfalls die Netzwerk-Summe. Diese Liste umfasst die Tabellen der Manhunt-, Playtime- und Manhunt-Leaderboard-Pfade, nicht die unveränderten Core-/Lobby-Freundes-, Report-, Reward- und Session-Tabellen.

## Plugin-Messaging

`voicenation:main` verwendet das Workspace-Wireformat: `writeUTF(action)`, `writeInt(argCount)`, danach genau `argCount` UTF-Argumente. Der Empfänger prüft Argumentanzahl und nachgestellte Bytes.

| Richtung | Action / Daten | Verhalten |
|---|---|---|
| Core → Lobby / Manhunt | `PLAYTIME_REQUEST`: `requestId`, `targetUuid` | Backend-Plugin löst den online Spieler auf, liest `%player_seconds_played%` (Fallback `Statistic.PLAY_ONE_MINUTE / 20`) und antwortet. |
| Lobby / Manhunt → Core | `PLAYTIME_RESPONSE`: `requestId`, `targetUuid`, `playtimeSeconds` | Offizielle lokale Sekunden; Core korreliert per Request-ID/Backend und aktualisiert dessen Serverzeile sowie die Summe. |
| Core → Manhunt | `PARTY_RESERVE_PRIVATE`: `enabled`, `leaderUuid` | Exakt zwei Argumente; `enabled` ist `true`/`false`. Reserviert bzw. löst die private Runde und gibt dem online Party-Leader das Start-Item. Die UUID ist maßgeblich, nicht der Plugin-Message-Carrier. Solange reserviert ist, startet der automatische Countdown nicht. |

`BungeeCord` wird nur ausgehend für zwei UTF-Felder (`Connect`, `<hub-server>`) genutzt: Hotbar-Slot 8 und Rundenausgang senden Spieler zurück zur Lobby. Die Runde endet nach 10 Sekunden Siegerehrung; anschließend wird `restart` ausgeführt, bei nicht verfügbarem Befehl `Bukkit.shutdown()`. Channels werden beim Disable deregistriert.

## Konfiguration, Weltlebenszyklus und Deployment

Alle Schlüssel aus `src/main/resources/config.yml`:

| Schlüssel | Default | Bedeutung |
|---|---|---|
| `database.host` | `172.18.0.1` | MariaDB-Host. |
| `database.port` | `3306` | MariaDB-Port. |
| `database.schema` | `s52_voicenationNetzwerk` | Gemeinsames Schema. |
| `database.username` | `root` | Überschreibbar durch `VN_DB_USERNAME`. |
| `database.password` | leer | Überschreibbar durch `VN_DB_PASSWORD`. |
| `database.pool-size` | `10` | HikariCP-Poolgröße. |
| `database.connection-timeout-ms` | `10000` | HikariCP-Verbindungs-Timeout. |
| `server-name` | `manhunt-1` | Schlüssel in `vn_server_playtime`; wird kleingeschrieben und muss dem Velocity-Backendnamen entsprechen. |
| `hub-server` | `lobby` | Ziel für Velocity-Connect. |
| `min-players` / `max-players` | `2` / `8` | Rundengröße. |
| `lobby-countdown-seconds` | `20` | Automatischer Warte-Countdown. |
| `headstart-seconds` | `30` | Hunter-Headstart. |
| `compass-cooldown-ms` | `1000` | Tracker-Rechtsklick-Cooldown. |
| `waiting-lobby.world` | `waiting_lobby` | Persistente Void-Welt; wird beim Reset nicht gelöscht. |
| `waiting-lobby.x/y/z` | `0.5 / 65.0 / 0.5` | Wartelobby-Spawnkoordinaten. |
| `waiting-lobby.yaw/pitch` | `0 / 0` | Blickrichtung des Wartelobby-Spawns. |

Wird `waiting_lobby` neu erstellt, erzeugt `VoidChunkGenerator` leere Chunks; `VoidWorldManager` setzt eine 5×5-Quarzplattform bei Y=64, Spawn `0.5,65,0.5`, deaktiviert Tages-/Wetterzyklus, Mobspawns, Feuer-Tick und Advancement-Ankündigungen und setzt die Zeit auf 6000. `/voidworld create` nutzt denselben Generator und erzeugt ebenfalls die Plattform.

Beim Plugin-Disable wird nur dann bereinigt, wenn der GameManager in `HEADSTART`, `INGAME` oder `ENDING` steht. Für `world`, `world_nether` und `world_the_end` versucht das Plugin `Bukkit.unloadWorld(world, false)` und löscht anschließend den jeweiligen Ordner rekursiv; schlägt das Unload fehl, bleibt dieser Ordner erhalten und es wird gewarnt. `waiting_lobby` wird nicht angerührt. Ein harter Prozessabbruch löst `onDisable()` nicht aus. Die Standard-Spielwelten müssen auf dem Manhunt-Backend liegen, da der Reset diese festen Namen verwendet.

Der Release-Workflow entfernt **vor dem Upload** serverseitig alle passenden alten JARs mit `rm -f "${PELICAN_PLUGIN_DIR}/VoiceNation-Manhunt-*.jar"` (Repository-Name plus Versionsglob). Der Deploy-Job läuft nur, wenn `vars.PELICAN_PLUGIN_DIR` und `vars.PELICAN_SERVER_ID` gesetzt sind. Er verwendet die Secrets `VPS_HOST`, `VPS_USER`, `VPS_SSH_KEY`; `PELICAN_SERVER_ID` ist die Wings-Server-ID. Das Upload-Artefakt schließt `*-plain.jar` aus.
