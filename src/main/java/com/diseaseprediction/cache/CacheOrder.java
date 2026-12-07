package com.diseaseprediction.cache;

import com.diseaseprediction.security.access.AccessGuardOrder;

/**
 * Order of the caching aspects. After the Personal Data Access Guard, so its checks and audit run
 * first; before Spring's transaction interceptor (lowest precedence), so an eviction runs after the
 * method's own transaction has committed.
 */
public final class CacheOrder {

    /** {@link CacheEvictionAspect} and {@link CachingAspect}. */
    public static final int CACHE = AccessGuardOrder.OWNERSHIP + 10;

    private CacheOrder() {}
}
