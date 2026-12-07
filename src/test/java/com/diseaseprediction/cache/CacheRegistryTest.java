package com.diseaseprediction.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.diseaseprediction.cache.CacheRegistry.EvictionSource;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;

/** Bonus AOP component: the caches, their epoch and their counters. */
class CacheRegistryTest {

    private final CacheRegistry registry =
            new CacheRegistry(
                    new CacheProperties(
                            Map.of(
                                    "short", new CacheProperties.Spec(Duration.ofMillis(80), 100),
                                    "small", new CacheProperties.Spec(Duration.ofMinutes(1), 1)),
                            false));

    @Test
    void aStoredValueIsFoundUntilItExpires() throws Exception {
        assertThat(registry.putIfCurrent("short", "k", "v", registry.epoch("short"))).isTrue();
        assertThat(registry.lookup("short", "k")).contains("v");

        Thread.sleep(150);

        assertThat(registry.lookup("short", "k")).isEmpty();
    }

    @Test
    void aNullResultIsStoredAsTheNullMarker() {
        registry.putIfCurrent("short", "k", null, registry.epoch("short"));

        assertThat(registry.lookup("short", "k")).containsSame(CacheRegistry.NULL_VALUE);
    }

    @Test
    void aValueLoadedBeforeAnEvictionIsNotStored() {
        long before = registry.epoch("small");
        registry.evict("small", "k", EvictionSource.LOCAL);

        assertThat(registry.putIfCurrent("small", "k", "stale", before)).isFalse();
        assertThat(registry.lookup("small", "k")).isEmpty();
        assertThat(registry.statistics())
                .filteredOn(stats -> stats.name().equals("small"))
                .singleElement()
                .extracting(CacheStatistics::stalePutsRejected)
                .isEqualTo(1L);
    }

    @Test
    void evictionsRemoveOneKeyOrAllAndAreCountedBySource() {
        registry.putIfCurrent("small", "a", "1", registry.epoch("small"));
        registry.putIfCurrent("short", "b", "2", registry.epoch("short"));

        registry.evict("small", "a", EvictionSource.REMOTE);
        registry.evictEverything(EvictionSource.RESET);
        registry.evictAll("short", EvictionSource.LOCAL);

        assertThat(registry.lookup("small", "a")).isEmpty();
        assertThat(registry.lookup("short", "b")).isEmpty();
        CacheStatistics small = stats("small");
        assertThat(small.remoteEvictions()).isEqualTo(1);
        assertThat(small.resets()).isEqualTo(1);
        assertThat(stats("short").localEvictions()).isEqualTo(1);
    }

    @Test
    void hitsMissesAndTheSizeLimitAreCounted() {
        registry.lookup("small", "x");
        registry.putIfCurrent("small", "x", "1", registry.epoch("small"));
        registry.lookup("small", "x");
        registry.putIfCurrent("small", "y", "2", registry.epoch("small"));
        registry.lookup("small", "x");

        CacheStatistics small = stats("small");
        assertThat(small.hits()).isGreaterThanOrEqualTo(1);
        assertThat(small.misses()).isGreaterThanOrEqualTo(1);
        assertThat(small.hitRate()).isBetween(0.0, 1.0);
        assertThat(small.ttl()).isEqualTo(Duration.ofMinutes(1));
        assertThat(small.maxSize()).isEqualTo(1);
    }

    @Test
    void anUnknownCacheIsAConfigurationError() {
        assertThat(registry.isConfigured("missing")).isFalse();
        assertThatThrownBy(() -> registry.lookup("missing", "k"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.cache.caches");
    }

    @Test
    void theHitRateOfAnUnusedCacheIsZero() {
        assertThat(stats("short").hitRate()).isZero();
    }

    @Test
    void invalidSettingsAreRefused() {
        assertThatThrownBy(
                        () ->
                                new CacheProperties(
                                        Map.of("c", new CacheProperties.Spec(Duration.ZERO, 1)),
                                        true))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                new CacheProperties(
                                        Map.of(
                                                "c",
                                                new CacheProperties.Spec(Duration.ofSeconds(1), 0)),
                                        true))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new CacheProperties(null, true).caches()).isEmpty();
    }

    private CacheStatistics stats(String name) {
        return registry.statistics().stream()
                .filter(stats -> stats.name().equals(name))
                .findFirst()
                .orElseThrow();
    }
}
