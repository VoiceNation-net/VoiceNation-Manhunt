package com.voicenation.manhunt.database;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.bukkit.plugin.java.JavaPlugin;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class DatabaseManager implements AutoCloseable {
    private final JavaPlugin plugin;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private volatile HikariDataSource dataSource;
    private volatile CompletableFuture<Void> startup;

    public DatabaseManager(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public synchronized CompletableFuture<Void> start() {
        if (startup != null) return startup;
        startup = CompletableFuture.runAsync(() -> {
            HikariConfig config = new HikariConfig();
            String host = plugin.getConfig().getString("database.host", "localhost");
            int port = plugin.getConfig().getInt("database.port", 3306);
            String schema = plugin.getConfig().getString("database.schema", "voicenation");
            String username = System.getenv().getOrDefault("VN_DB_USERNAME",
                    plugin.getConfig().getString("database.username", "root"));
            String password = System.getenv().getOrDefault("VN_DB_PASSWORD",
                    plugin.getConfig().getString("database.password", ""));
            config.setJdbcUrl("jdbc:mariadb://" + host + ":" + port + "/" + schema
                    + "?useUnicode=true&characterEncoding=utf8");
            config.setDriverClassName("org.mariadb.jdbc.Driver");
            config.setUsername(username);
            config.setPassword(password);
            config.setMaximumPoolSize(Math.max(1, plugin.getConfig().getInt("database.pool-size", 10)));
            config.setConnectionTimeout(Math.max(1000,
                    plugin.getConfig().getLong("database.connection-timeout-ms", 10000)));
            config.setPoolName("VoiceNation-Manhunt");
            dataSource = new HikariDataSource(config);
            try (Connection connection = dataSource.getConnection();
                 Statement statement = connection.createStatement()) {
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS vn_players ("
                        + "uuid VARCHAR(36) PRIMARY KEY, username VARCHAR(32) NOT NULL, "
                        + "is_bedrock BOOLEAN NOT NULL DEFAULT FALSE, last_seen BIGINT NOT NULL)");
                statement.executeUpdate("ALTER TABLE vn_players ADD COLUMN IF NOT EXISTS "
                        + "total_playtime_seconds BIGINT NOT NULL DEFAULT 0");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS vn_server_playtime ("
                        + "uuid VARCHAR(36) NOT NULL, server_name VARCHAR(32) NOT NULL, "
                        + "seconds BIGINT NOT NULL DEFAULT 0, PRIMARY KEY (uuid, server_name))");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS vn_leaderboard_stats ("
                        + "gamemode VARCHAR(32) NOT NULL, uuid VARCHAR(36) NOT NULL, "
                        + "username VARCHAR(32) NOT NULL, score BIGINT NOT NULL DEFAULT 0, "
                        + "PRIMARY KEY (gamemode, uuid))");
                statement.executeUpdate("INSERT IGNORE INTO vn_server_playtime (uuid, server_name, seconds) "
                        + "SELECT p.uuid, 'lobby', p.total_playtime_seconds FROM vn_players p "
                        + "WHERE p.total_playtime_seconds > 0 AND NOT EXISTS "
                        + "(SELECT 1 FROM vn_server_playtime s WHERE s.uuid=p.uuid)");
            } catch (SQLException exception) {
                close();
                throw new CompletionException(exception);
            }
        }, executor);
        return startup;
    }

    public CompletableFuture<Void> synchronizePlaytime(UUID uuid, String username, boolean bedrock,
                                                        long seconds) {
        long boundedSeconds = Math.max(0, seconds);
        long lastSeen = System.currentTimeMillis();
        String serverName = plugin.getConfig().getString("server-name", "manhunt-1").toLowerCase(Locale.ROOT);
        return start().thenRunAsync(() -> {
            try (Connection connection = dataSource.getConnection()) {
                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO vn_players (uuid, username, is_bedrock, last_seen, total_playtime_seconds) "
                                + "VALUES (?, ?, ?, ?, 0) ON DUPLICATE KEY UPDATE username=VALUES(username), "
                                + "is_bedrock=VALUES(is_bedrock), last_seen=VALUES(last_seen)")) {
                    statement.setString(1, uuid.toString());
                    statement.setString(2, username);
                    statement.setBoolean(3, bedrock);
                    statement.setLong(4, lastSeen);
                    statement.executeUpdate();
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO vn_server_playtime (uuid, server_name, seconds) VALUES (?, ?, ?) "
                                + "ON DUPLICATE KEY UPDATE seconds=GREATEST(seconds, VALUES(seconds))")) {
                    statement.setString(1, uuid.toString());
                    statement.setString(2, serverName);
                    statement.setLong(3, boundedSeconds);
                    statement.executeUpdate();
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "UPDATE vn_players SET total_playtime_seconds=(SELECT COALESCE(SUM(seconds), 0) "
                                + "FROM vn_server_playtime WHERE uuid=?) WHERE uuid=?")) {
                    statement.setString(1, uuid.toString());
                    statement.setString(2, uuid.toString());
                    statement.executeUpdate();
                }
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        }, executor);
    }

    public CompletableFuture<Long> otherServerPlaytime(UUID uuid) {
        String serverName = plugin.getConfig().getString("server-name", "manhunt-1").toLowerCase(Locale.ROOT);
        return start().thenApplyAsync(ignored -> {
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "SELECT COALESCE(SUM(seconds), 0) FROM vn_server_playtime "
                                 + "WHERE uuid=? AND server_name <> ?")) {
                statement.setString(1, uuid.toString());
                statement.setString(2, serverName);
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next()) throw new SQLException("Other-server playtime query returned no result.");
                    return result.getLong(1);
                }
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        }, executor);
    }

    public CompletableFuture<Long> localServerPlaytime(UUID uuid) {
        String serverName = plugin.getConfig().getString("server-name", "manhunt-1").toLowerCase(Locale.ROOT);
        return start().thenApplyAsync(ignored -> {
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "SELECT COALESCE(MAX(seconds), 0) FROM vn_server_playtime "
                                 + "WHERE uuid=? AND server_name=?")) {
                statement.setString(1, uuid.toString());
                statement.setString(2, serverName);
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next()) throw new SQLException("Local-server playtime query returned no result.");
                    return result.getLong(1);
                }
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        }, executor);
    }

    public CompletableFuture<Void> incrementManhuntScore(UUID uuid, String username) {
        return start().thenRunAsync(() -> {
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "INSERT INTO vn_leaderboard_stats (gamemode, uuid, username, score) "
                                 + "VALUES ('manhunt', ?, ?, 1) ON DUPLICATE KEY UPDATE "
                                 + "username=VALUES(username), score=score+1")) {
                statement.setString(1, uuid.toString());
                statement.setString(2, username);
                statement.executeUpdate();
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        }, executor);
    }

    @Override
    public synchronized void close() {
        if (dataSource != null) {
            dataSource.close();
            dataSource = null;
        }
        executor.shutdown();
    }
}
