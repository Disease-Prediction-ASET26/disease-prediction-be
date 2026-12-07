package com.diseaseprediction.cache;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Caches the return value of a Spring bean method (bonus AOP component, method cache). Enforced by
 * {@link CachingAspect}. The cache must be configured under {@code app.cache.caches.<name>} with
 * its time to live and size.
 *
 * <p>Put it on methods called from outside the bean: Spring AOP does not see calls from the same
 * class. Cache only small, immutable values, never JPA entities or health data.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Cached {

    /** The configured cache to use. */
    String cache();

    /**
     * SpEL over the method arguments by name, such as {@code #identityId}. Empty means all
     * arguments together. The value is turned into a string, so evictions from other instances can
     * name the same key.
     */
    String key() default "";

    /**
     * SpEL that, when true, keeps the result out of the cache. It sees the arguments and the return
     * value as {@code #result}, for example {@code #result.isEmpty()}.
     */
    String unless() default "";
}
