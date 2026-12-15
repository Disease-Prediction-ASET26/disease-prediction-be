package com.diseaseprediction.observability;

import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

@Configuration
class TraceConfiguration {
    @Bean
    @ConditionalOnProperty(name = "app.tracing.enabled", havingValue = "true")
    SpanExporter safeSpanExporter(
            @Value("${management.opentelemetry.tracing.export.otlp.endpoint}") String endpoint,
            @Value("${DEPLOYMENT_ENVIRONMENT:local}") String environment) {
        return new SafeSpanExporter(
                OtlpHttpSpanExporter.builder()
                        .setEndpoint(endpoint)
                        .setConnectTimeout(Duration.ofSeconds(2))
                        .setTimeout(Duration.ofSeconds(3))
                        .build(),
                environment);
    }
}
