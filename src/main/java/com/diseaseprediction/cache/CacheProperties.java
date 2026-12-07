package com.diseaseprediction.cache;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.util.Map;

/**
 * The caches of the method cache (bonus AOP component).
 *
 * @param caches each cache by name, with its time to live and maximum number of entries
 * @param clusterInvalidation whether evictions are broadcast to the other backend instances with
 *     PostgreSQL {@code LISTEN/NOTIFY}
 */
@ConfigurationProperties("app.cache")
public record CacheProperties(
        Map<String, Spec> caches, @DefaultValue("true") boolean clusterInvalidation) {

    public CacheProperties {
        caches = caches == null ? Map.of() : Map.copyOf(caches);
        caches.forEach(
                (name, spec) -> {
                    if (spec.ttl().isNegative() || spec.ttl().isZero()) {
                        throw new IllegalArgumentException(
                                "app.cache.caches." + name + ".ttl must be positive");
                    }
                    if (spec.maxSize() < 1) {
                        throw new IllegalArgumentException(
                                "app.cache.caches." + name + ".max-size must be at least 1");
                    }
                });
    }

    /**
     * @param ttl how long an entry is used after it was stored
     * @param maxSize the most entries kept; the least recently used ones go first
     */
    public record Spec(@DefaultValue("30s") Duration ttl, @DefaultValue("10000") long maxSize) {}
}
