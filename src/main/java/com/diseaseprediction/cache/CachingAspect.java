package com.diseaseprediction.cache;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * Enforces {@link Cached} (bonus AOP component): answers from the cache when it can, otherwise
 * calls the method and stores the result. The epoch read before the call keeps a value that an
 * eviction made stale during the call out of the cache. Exceptions are never cached.
 */
@Aspect
@Component
@Order(CacheOrder.CACHE)
public class CachingAspect {

    private final CacheRegistry registry;
    private final CacheKeyResolver keys;

    public CachingAspect(CacheRegistry registry, CacheKeyResolver keys) {
        this.registry = registry;
        this.keys = keys;
    }

    @Around("@annotation(cached)")
    public Object cache(ProceedingJoinPoint call, Cached cached) throws Throwable {
        String key = keys.key(call, cached.key(), null);
        if (key == null) {
            return call.proceed();
        }
        Optional<Object> stored = registry.lookup(cached.cache(), key);
        if (stored.isPresent()) {
            return stored.get() == CacheRegistry.NULL_VALUE ? null : stored.get();
        }
        long epoch = registry.epoch(cached.cache());
        Object result = call.proceed();
        if (!keys.isTrue(call, cached.unless(), result)) {
            registry.putIfCurrent(cached.cache(), key, result, epoch);
        }
        return result;
    }
}
