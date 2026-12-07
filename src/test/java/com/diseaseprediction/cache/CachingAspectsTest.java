package com.diseaseprediction.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.context.annotation.Import;
import org.springframework.stereotype.Component;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bonus AOP component: {@link CachingAspect} and {@link CacheEvictionAspect} on real Spring
 * proxies, with a transaction manager that has no database, so commit and rollback can be driven by
 * the test.
 */
@SpringJUnitConfig(CachingAspectsTest.Config.class)
@TestPropertySource(
        properties = {"app.cache.caches.people.ttl=1m", "app.cache.caches.people.max-size=100"})
class CachingAspectsTest {

    @Configuration
    @EnableAspectJAutoProxy
    @Import({
        CacheRegistry.class,
        CacheKeyResolver.class,
        CachingAspect.class,
        CacheEvictionAspect.class,
        Directory.class,
        Changes.class
    })
    static class Config {
        @Bean
        TransactionTemplate transactions() {
            return new TransactionTemplate(new InMemoryTransactions());
        }
    }

    /** The cached service under test. */
    @Component("directory")
    static class Directory {
        final AtomicInteger calls = new AtomicInteger();

        @Cached(cache = "people", key = "#id")
        public String name(String id) {
            calls.incrementAndGet();
            return "name-" + id + "-" + calls.get();
        }

        @Cached(cache = "people", key = "'opt:' + #id", unless = "#result.isEmpty()")
        public Optional<String> maybe(String id) {
            calls.incrementAndGet();
            return id.startsWith("known") ? Optional.of(id) : Optional.empty();
        }

        @Cached(cache = "people")
        public String joined(String a, int b) {
            calls.incrementAndGet();
            return a + b;
        }

        @Cached(cache = "people", key = "#id")
        public String nothing(String id) {
            calls.incrementAndGet();
            return null;
        }

        @Cached(cache = "people", key = "#id")
        public String failing(String id) {
            calls.incrementAndGet();
            throw new IllegalStateException("boom");
        }

        @Cached(cache = "people", key = "null")
        public String uncacheable() {
            calls.incrementAndGet();
            return "x";
        }

        /** Methods, not the field: the test talks to a Spring proxy. */
        public int callCount() {
            return calls.get();
        }

        public void resetCalls() {
            calls.set(0);
        }

        public String keyOf(String alias) {
            return alias.replace("alias-", "");
        }
    }

    /** Methods that change data and evict. */
    @Component
    static class Changes {
        @EvictCache(cache = "people", key = "#id")
        public void rename(String id) {}

        @EvictCache(cache = "people", key = "@directory.keyOf(#alias)")
        public void renameByAlias(String alias) {}

        @EvictCache(cache = "people", key = "#result")
        public String create(String id) {
            return id;
        }

        @EvictCache(cache = "people", allEntries = true)
        @EvictCache(cache = "people", key = "#id")
        public void reset(String id) {}

        @EvictCache(cache = "people", key = "null")
        public void nobody() {}

        @EvictCache(cache = "people", key = "#id")
        public void failing(String id) {
            throw new IllegalStateException("not saved");
        }
    }

    @Autowired private Directory directory;
    @Autowired private Changes changes;
    @Autowired private CacheRegistry registry;
    @Autowired private TransactionTemplate transactions;
    @MockitoBean private ClusterCacheInvalidation cluster;

    @BeforeEach
    void emptyCaches() {
        registry.evictAll("people", CacheRegistry.EvictionSource.RESET);
        directory.resetCalls();
    }

    @Test
    void aSecondCallIsAnsweredFromTheCache() {
        assertThat(directory.name("1")).isEqualTo("name-1-1");
        assertThat(directory.name("1")).isEqualTo("name-1-1");
        assertThat(directory.name("2")).isEqualTo("name-2-2");
        assertThat(directory.callCount()).isEqualTo(2);
    }

    @Test
    void unlessKeepsEmptyResultsOutOfTheCache() {
        directory.maybe("unknown");
        directory.maybe("unknown");
        directory.maybe("known-1");
        directory.maybe("known-1");
        assertThat(directory.callCount()).isEqualTo(3);
    }

    @Test
    void withoutAKeyAllArgumentsFormTheKey() {
        directory.joined("a", 1);
        directory.joined("a", 1);
        directory.joined("a", 2);
        assertThat(directory.callCount()).isEqualTo(2);
    }

    @Test
    void aNullResultIsCachedAndExceptionsAreNot() {
        assertThat(directory.nothing("n")).isNull();
        assertThat(directory.nothing("n")).isNull();
        assertThat(directory.callCount()).isEqualTo(1);

        assertThatThrownBy(() -> directory.failing("f")).hasMessage("boom");
        assertThatThrownBy(() -> directory.failing("f")).hasMessage("boom");
        assertThat(directory.callCount()).isEqualTo(3);
    }

    @Test
    void aNullKeySkipsTheCache() {
        directory.uncacheable();
        directory.uncacheable();
        assertThat(directory.callCount()).isEqualTo(2);
    }

    @Test
    void anEvictionOutsideATransactionHappensAtOnceAndIsAnnounced() {
        directory.name("1");

        changes.rename("1");

        assertThat(directory.name("1")).isEqualTo("name-1-2");
        verify(cluster).announce("people", "1");
    }

    @Test
    void keysCanComeFromABeanOrTheResult() {
        directory.name("7");
        directory.name("8");

        changes.renameByAlias("alias-7");
        changes.create("8");

        assertThat(directory.name("7")).endsWith("-3");
        assertThat(directory.name("8")).endsWith("-4");
    }

    @Test
    void repeatedAnnotationsAllApply() {
        directory.name("1");
        directory.joined("b", 2);

        changes.reset("1");

        directory.name("1");
        directory.joined("b", 2);
        assertThat(directory.callCount()).isEqualTo(4);
        verify(cluster).announce("people", null);
        verify(cluster).announce("people", "1");
    }

    @Test
    void aNullEvictionKeyOrAFailedMethodEvictsNothing() {
        directory.name("1");

        changes.nobody();
        assertThatThrownBy(() -> changes.failing("1")).hasMessage("not saved");

        assertThat(directory.name("1")).isEqualTo("name-1-1");
        verify(cluster, never()).announce(any(), any());
    }

    @Test
    void insideATransactionTheEntryStaysUntilCommit() {
        directory.name("1");

        transactions.executeWithoutResult(
                status -> {
                    changes.rename("1");
                    // Not committed yet: other requests still see the committed value.
                    assertThat(directory.name("1")).isEqualTo("name-1-1");
                });

        assertThat(directory.name("1")).isEqualTo("name-1-2");
        verify(cluster).announce("people", "1");
    }

    @Test
    void aRolledBackTransactionLeavesTheCacheAlone() {
        directory.name("1");

        transactions.executeWithoutResult(
                status -> {
                    changes.rename("1");
                    status.setRollbackOnly();
                });

        assertThat(directory.name("1")).isEqualTo("name-1-1");
    }

    /** A transaction manager with no resource: only synchronizations, commit and rollback. */
    static class InMemoryTransactions extends AbstractPlatformTransactionManager {
        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {}

        @Override
        protected void doCommit(DefaultTransactionStatus status) {}

        @Override
        protected void doRollback(DefaultTransactionStatus status) {}
    }
}
