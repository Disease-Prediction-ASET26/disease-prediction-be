package com.diseaseprediction.cache;

import java.time.Duration;

/**
 * Counters of one cache since the backend instance started (bonus AOP component).
 *
 * @param size entries currently stored (an estimate)
 * @param hits lookups answered from the cache
 * @param misses lookups that called the method
 * @param expiredOrEvictedBySize entries dropped by the time to live or the size limit
 * @param localEvictions explicit evictions from this instance
 * @param remoteEvictions evictions received from other instances
 * @param resets the cache was emptied because notifications may have been missed
 * @param stalePutsRejected loaded values not stored because an eviction happened during the load
 */
public record CacheStatistics(
        String name,
        Duration ttl,
        long maxSize,
        long size,
        long hits,
        long misses,
        long expiredOrEvictedBySize,
        long localEvictions,
        long remoteEvictions,
        long resets,
        long stalePutsRejected) {

    /** Hits per lookup, 0 when there were none. */
    public double hitRate() {
        long lookups = hits + misses;
        return lookups == 0 ? 0 : (double) hits / lookups;
    }
}
