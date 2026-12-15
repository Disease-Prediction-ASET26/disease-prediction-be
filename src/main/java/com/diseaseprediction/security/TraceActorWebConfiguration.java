package com.diseaseprediction.security;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Registers actor trace tagging inside MVC, after the Spring Security filter chain. */
@Configuration
@ConditionalOnBean(TraceActorIdGenerator.class)
class TraceActorWebConfiguration implements WebMvcConfigurer {
    private final TraceActorIdGenerator actorIds;

    TraceActorWebConfiguration(TraceActorIdGenerator actorIds) {
        this.actorIds = actorIds;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new TraceActorInterceptor(actorIds)).order(Integer.MAX_VALUE);
    }
}
