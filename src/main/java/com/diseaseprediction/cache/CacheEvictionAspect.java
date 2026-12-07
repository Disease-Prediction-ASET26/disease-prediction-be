package com.diseaseprediction.cache;

import com.diseaseprediction.cache.CacheRegistry.EvictionSource;

import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.annotation.AfterReturning;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Set;

/**
 * Enforces {@link EvictCache} (bonus AOP component), after the method returned normally.
 *
 * <ul>
 *   <li>The keys are worked out right away, while the arguments and the result are at hand.
 *   <li>If a transaction is still open (the caller's), this instance evicts after it commits, and
 *       the notification to the other instances is sent inside it. PostgreSQL delivers a {@code
 *       NOTIFY} only on commit, so a rollback changes no cache anywhere.
 *   <li>Otherwise the method's own transaction has already committed, because this aspect runs
 *       outside Spring's transaction interceptor ({@link CacheOrder}), so it evicts at once.
 * </ul>
 */
@Aspect
@Component
@Order(CacheOrder.CACHE)
public class CacheEvictionAspect {

    private final CacheRegistry registry;
    private final CacheKeyResolver keys;
    private final ClusterCacheInvalidation cluster;

    public CacheEvictionAspect(
            CacheRegistry registry, CacheKeyResolver keys, ClusterCacheInvalidation cluster) {
        this.registry = registry;
        this.keys = keys;
        this.cluster = cluster;
    }

    @AfterReturning(
            pointcut =
                    "@annotation(com.diseaseprediction.cache.EvictCache)"
                            + " || @annotation(com.diseaseprediction.cache.EvictCaches)",
            returning = "result")
    public void evict(JoinPoint call, Object result) {
        Set<EvictCache> evictions =
                AnnotatedElementUtils.findMergedRepeatableAnnotations(
                        ((MethodSignature) call.getSignature()).getMethod(), EvictCache.class);
        for (EvictCache eviction : evictions) {
            String key = eviction.allEntries() ? null : keys.key(call, eviction.key(), result);
            if (!eviction.allEntries() && key == null) {
                continue;
            }
            schedule(eviction.cache(), key);
        }
    }

    private void schedule(String cache, String key) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            cluster.announce(cache, key);
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            evictHere(cache, key);
                        }
                    });
        } else {
            evictHere(cache, key);
            cluster.announce(cache, key);
        }
    }

    private void evictHere(String cache, String key) {
        if (key == null) {
            registry.evictAll(cache, EvictionSource.LOCAL);
        } else {
            registry.evict(cache, key, EvictionSource.LOCAL);
        }
    }
}
