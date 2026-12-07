package com.diseaseprediction.cache;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Removes entries from a cache after the annotated method returns normally (bonus AOP component).
 * Enforced by {@link CacheEvictionAspect}. When the method runs inside a transaction, the entries
 * are removed only after that transaction commits, so a rollback leaves the cache as it was. Every
 * backend instance removes them, through {@link ClusterCacheInvalidation}.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Repeatable(EvictCaches.class)
public @interface EvictCache {

    String cache();

    /**
     * SpEL for the key, over the arguments by name and {@code #result}. Beans can be called with
     * {@code @beanName}, for example {@code @identityDirectory.identityIdOf(#userId)}. A {@code
     * null} key evicts nothing.
     */
    String key() default "";

    /** Remove every entry of the cache instead of one key. */
    boolean allEntries() default false;
}
