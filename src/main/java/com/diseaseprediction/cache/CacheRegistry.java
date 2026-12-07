package com.diseaseprediction.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The configured caches (bonus AOP component). Each one is a Caffeine cache with a time to live and
 * a size limit, plus an <em>epoch</em>: a counter that every eviction increases.
 *
 * <p>The epoch closes a race. A request that misses reads the value from the database. If an
 * eviction happens while it reads, the value it read may already be old, so {@link #putIfCurrent}
 * stores it only when the epoch is still the one seen before the read. Keys are strings, so an
 * eviction sent by another backend instance names exactly the same entry.
 */
@Component
@EnableConfigurationProperties(CacheProperties.class)
public class CacheRegistry {

    /** Stands for a {@code null} return value, which Caffeine cannot store. */
    static final Object NULL_VALUE = new Object();

    private final Map<String, MethodCache> caches = new LinkedHashMap<>();

    public CacheRegistry(CacheProperties properties) {
        properties.caches().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> caches.put(entry.getKey(), new MethodCache(entry.getValue())));
    }

    /** The stored value, {@link #NULL_VALUE} for a stored {@code null}, or empty on a miss. */
    public Optional<Object> lookup(String cache, String key) {
        MethodCache methodCache = require(cache);
        Object value = methodCache.store.getIfPresent(key);
        return Optional.ofNullable(value);
    }

    /** Read before loading a value; pass it to {@link #putIfCurrent}. */
    public long epoch(String cache) {
        return require(cache).epoch.get();
    }

    /**
     * Stores a freshly loaded value unless an eviction happened since {@code epochBeforeLoad}.
     *
     * @return whether the value was stored
     */
    public boolean putIfCurrent(String cache, String key, Object value, long epochBeforeLoad) {
        MethodCache methodCache = require(cache);
        // The epoch is checked under the cache's lock that evictions also take, so an eviction
        // cannot slip in between the check and the put.
        synchronized (methodCache) {
            if (methodCache.epoch.get() != epochBeforeLoad) {
                methodCache.stalePutsRejected.incrementAndGet();
                return false;
            }
            methodCache.store.put(key, value == null ? NULL_VALUE : value);
            return true;
        }
    }

    public void evict(String cache, String key, EvictionSource source) {
        MethodCache methodCache = require(cache);
        synchronized (methodCache) {
            methodCache.epoch.incrementAndGet();
            methodCache.store.invalidate(key);
        }
        methodCache.count(source);
    }

    public void evictAll(String cache, EvictionSource source) {
        MethodCache methodCache = require(cache);
        synchronized (methodCache) {
            methodCache.epoch.incrementAndGet();
            methodCache.store.invalidateAll();
        }
        methodCache.count(source);
    }

    /** Empties every cache, e.g. when evictions from other instances may have been missed. */
    public void evictEverything(EvictionSource source) {
        caches.keySet().forEach(name -> evictAll(name, source));
    }

    public boolean isConfigured(String cache) {
        return caches.containsKey(cache);
    }

    /** Counters of every cache, by name. */
    public List<CacheStatistics> statistics() {
        return caches.entrySet().stream()
                .map(entry -> entry.getValue().statistics(entry.getKey()))
                .sorted(Comparator.comparing(CacheStatistics::name))
                .toList();
    }

    private MethodCache require(String cache) {
        MethodCache methodCache = caches.get(cache);
        if (methodCache == null) {
            throw new IllegalStateException(
                    "Cache '" + cache + "' is not configured under app.cache.caches");
        }
        return methodCache;
    }

    /** Where an eviction came from, counted separately in the statistics. */
    public enum EvictionSource {
        /** An {@link EvictCache} method of this instance. */
        LOCAL,
        /** A notification from another backend instance. */
        REMOTE,
        /** A reset, e.g. after the notification listener reconnected. */
        RESET
    }

    private static final class MethodCache {
        private final Cache<String, Object> store;
        private final CacheProperties.Spec spec;
        private final AtomicLong epoch = new AtomicLong();
        private final AtomicLong localEvictions = new AtomicLong();
        private final AtomicLong remoteEvictions = new AtomicLong();
        private final AtomicLong resets = new AtomicLong();
        private final AtomicLong stalePutsRejected = new AtomicLong();

        MethodCache(CacheProperties.Spec spec) {
            this.spec = spec;
            this.store =
                    Caffeine.newBuilder()
                            .expireAfterWrite(spec.ttl())
                            .maximumSize(spec.maxSize())
                            .recordStats()
                            .build();
        }

        void count(EvictionSource source) {
            switch (source) {
                case LOCAL -> localEvictions.incrementAndGet();
                case REMOTE -> remoteEvictions.incrementAndGet();
                case RESET -> resets.incrementAndGet();
            }
        }

        CacheStatistics statistics(String name) {
            var stats = store.stats();
            return new CacheStatistics(
                    name,
                    spec.ttl(),
                    spec.maxSize(),
                    store.estimatedSize(),
                    stats.hitCount(),
                    stats.missCount(),
                    stats.evictionCount(),
                    localEvictions.get(),
                    remoteEvictions.get(),
                    resets.get(),
                    stalePutsRejected.get());
        }
    }
}
