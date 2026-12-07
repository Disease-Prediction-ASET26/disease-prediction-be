package com.diseaseprediction.cache;

import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.context.expression.BeanFactoryResolver;
import org.springframework.context.expression.MethodBasedEvaluationContext;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.expression.Expression;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Evaluates the SpEL of {@link Cached} and {@link EvictCache} against a method call (bonus AOP
 * component). The arguments are visible by name, the return value as {@code #result}, and beans as
 * {@code @beanName}. Parsed expressions are kept, so each one is parsed once.
 */
@Component
public class CacheKeyResolver {

    private final SpelExpressionParser parser = new SpelExpressionParser();
    private final ParameterNameDiscoverer parameterNames = new DefaultParameterNameDiscoverer();
    private final Map<String, Expression> parsed = new ConcurrentHashMap<>();
    private final BeanFactoryResolver beans;

    public CacheKeyResolver(BeanFactory beanFactory) {
        this.beans = new BeanFactoryResolver(beanFactory);
    }

    /**
     * The cache key of a call: the expression's value as a string, or all arguments joined when the
     * expression is empty.
     *
     * @return the key, or {@code null} when the expression yields nothing
     */
    public String key(JoinPoint call, String expression, Object result) {
        if (expression == null || expression.isBlank()) {
            return Arrays.stream(call.getArgs())
                    .map(String::valueOf)
                    .collect(Collectors.joining("|"));
        }
        Object value = evaluate(call, expression, result);
        return value == null ? null : value.toString();
    }

    /** Whether a condition such as {@link Cached#unless()} is true for this call. */
    public boolean isTrue(JoinPoint call, String expression, Object result) {
        if (expression == null || expression.isBlank()) {
            return false;
        }
        return Boolean.TRUE.equals(evaluate(call, expression, result));
    }

    private Object evaluate(JoinPoint call, String expression, Object result) {
        MethodSignature signature = (MethodSignature) call.getSignature();
        MethodBasedEvaluationContext context =
                new MethodBasedEvaluationContext(
                        call.getTarget(), signature.getMethod(), call.getArgs(), parameterNames);
        context.setVariable("result", result);
        context.setBeanResolver(beans);
        return Objects.requireNonNull(parsed.computeIfAbsent(expression, parser::parseExpression))
                .getValue(context);
    }
}
