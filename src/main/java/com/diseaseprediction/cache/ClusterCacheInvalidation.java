package com.diseaseprediction.cache;

import com.diseaseprediction.cache.CacheRegistry.EvictionSource;

import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.UUID;

import javax.sql.DataSource;

/**
 * Tells the other backend instances to evict too (bonus AOP component). Production runs two
 * replicas, and each keeps its own cache in memory. Without this, a deactivated account would still
 * be let in by the other replica until its entry expires.
 *
 * <p>Uses PostgreSQL {@code LISTEN/NOTIFY}, so no extra service is needed. {@link #announce} sends
 * {@code pg_notify} on the caller's connection: inside a transaction, PostgreSQL delivers it only
 * if that transaction commits. A background thread holds one connection that listens, and evicts
 * what other instances announce. Its own announcements are skipped, because this instance evicts
 * them itself. When the listening connection fails, notifications may have been missed, so every
 * cache is emptied before listening again.
 */
@Component
public class ClusterCacheInvalidation implements SmartLifecycle {

    static final String CHANNEL = "pocket_doc_cache";

    private static final Logger log = LoggerFactory.getLogger(ClusterCacheInvalidation.class);
    private static final Duration POLL = Duration.ofSeconds(5);
    private static final Duration RECONNECT_DELAY = Duration.ofSeconds(5);

    private final CacheRegistry registry;
    private final JdbcTemplate jdbcTemplate;
    private final DataSource dataSource;
    private final boolean enabled;
    private final String instanceId = UUID.randomUUID().toString();
    private final JsonMapper json = JsonMapper.builder().build();

    private volatile boolean running;
    private volatile Thread listener;
    private volatile boolean listening;

    public ClusterCacheInvalidation(
            CacheRegistry registry,
            JdbcTemplate jdbcTemplate,
            DataSource dataSource,
            CacheProperties properties) {
        this.registry = registry;
        this.jdbcTemplate = jdbcTemplate;
        this.dataSource = dataSource;
        this.enabled = properties.clusterInvalidation();
    }

    /**
     * Sends an eviction to the other instances; {@code key == null} means all entries. Inside a
     * transaction, it is delivered when that transaction commits.
     */
    public void announce(String cache, String key) {
        if (!enabled) {
            return;
        }
        ObjectNode payload = json.createObjectNode();
        payload.put("origin", instanceId);
        payload.put("cache", cache);
        if (key != null) {
            payload.put("key", key);
        }
        jdbcTemplate.queryForList(
                "SELECT pg_notify(?, ?)", CHANNEL, json.writeValueAsString(payload));
    }

    /** Whether the listening connection is up; for tests and diagnostics. */
    public boolean isListening() {
        return listening;
    }

    @Override
    public void start() {
        if (!enabled || running) {
            return;
        }
        running = true;
        Thread thread = new Thread(this::listen, "cache-invalidation-listener");
        thread.setDaemon(true);
        listener = thread;
        thread.start();
    }

    @Override
    public void stop() {
        running = false;
        Thread thread = listener;
        if (thread != null) {
            thread.interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void listen() {
        boolean firstConnection = true;
        while (running) {
            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(true);
                try (Statement statement = connection.createStatement()) {
                    statement.execute("LISTEN " + CHANNEL);
                }
                if (!firstConnection) {
                    // Announcements sent while the connection was down are lost.
                    registry.evictEverything(EvictionSource.RESET);
                }
                firstConnection = false;
                listening = true;
                PGConnection notifications = connection.unwrap(PGConnection.class);
                while (running) {
                    PGNotification[] received =
                            notifications.getNotifications((int) POLL.toMillis());
                    if (received != null) {
                        for (PGNotification notification : received) {
                            apply(notification.getParameter());
                        }
                    }
                }
            } catch (SQLException failure) {
                listening = false;
                if (running) {
                    log.warn(
                            "Cache invalidation listener lost its connection ({}); retrying",
                            failure.getClass().getSimpleName());
                    firstConnection = false;
                    sleep();
                }
            } finally {
                listening = false;
            }
        }
    }

    /** Applies one announcement; ignores this instance's own and malformed ones. */
    void apply(String payload) {
        JsonNode message;
        try {
            message = json.readTree(payload);
        } catch (RuntimeException malformed) {
            log.warn("Ignoring a malformed cache invalidation");
            return;
        }
        if (instanceId.equals(message.path("origin").asString(null))) {
            return;
        }
        String cache = message.path("cache").asString(null);
        if (cache == null || !registry.isConfigured(cache)) {
            return;
        }
        String key = message.path("key").asString(null);
        if (key == null) {
            registry.evictAll(cache, EvictionSource.REMOTE);
        } else {
            registry.evict(cache, key, EvictionSource.REMOTE);
        }
    }

    private void sleep() {
        try {
            Thread.sleep(RECONNECT_DELAY.toMillis());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
