package com.diseaseprediction.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.AppenderBase;
import ch.qos.logback.core.spi.FilterReply;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.Filter;
import jakarta.servlet.ReadListener;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.slf4j.Marker;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.ManagementWebSecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.web.OAuth2ResourceServerWebSecurityAutoConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

@ExtendWith(OutputCaptureExtension.class)
class SafeRequestLoggingIntegrationTest {
    private static final String SECRET = "synthetic-private-canary";
    private static final AtomicReference<String> CONTROLLER_TRACE = new AtomicReference<>();
    private static final AtomicReference<String> SUCCESS_TRACE = new AtomicReference<>();
    private static final HttpClient CLIENT =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(
            exclude = {
                DataSourceAutoConfiguration.class,
                FlywayAutoConfiguration.class,
                HibernateJpaAutoConfiguration.class,
                SecurityAutoConfiguration.class,
                UserDetailsServiceAutoConfiguration.class,
                ServletWebSecurityAutoConfiguration.class,
                OAuth2ResourceServerWebSecurityAutoConfiguration.class,
                ManagementWebSecurityAutoConfiguration.class
            })
    @Import({FailureController.class, BrokenAdvice.class})
    static class TestApplication {
        @Bean
        FilterRegistrationBean<Filter> failureFilter() {
            FilterRegistrationBean<Filter> bean = new FilterRegistrationBean<>();
            bean.setFilter(
                    (request, response, chain) -> {
                        throw failure("filter");
                    });
            bean.addUrlPatterns("/probe/filter");
            return bean;
        }

        @Bean
        FilterRegistrationBean<Filter> asyncListenerFilter() {
            FilterRegistrationBean<Filter> bean = new FilterRegistrationBean<>();
            bean.setAsyncSupported(true);
            bean.setFilter(
                    (request, response, chain) -> {
                        AsyncContext async = request.startAsync();
                        async.addListener(
                                new AsyncListener() {
                                    public void onComplete(AsyncEvent event) {
                                        throw failure("listener");
                                    }

                                    public void onTimeout(AsyncEvent event) {}

                                    public void onError(AsyncEvent event) {}

                                    public void onStartAsync(AsyncEvent event) {}
                                });
                        async.getResponse().getWriter().write("ok");
                        async.complete();
                    });
            bean.addUrlPatterns("/probe/listener");
            return bean;
        }

        @Bean
        FilterRegistrationBean<Filter> asyncReadFailureFilter() {
            FilterRegistrationBean<Filter> bean = new FilterRegistrationBean<>();
            bean.setAsyncSupported(true);
            bean.setFilter(
                    (request, response, chain) -> {
                        request.startAsync();
                        request.getInputStream()
                                .setReadListener(
                                        new ReadListener() {
                                            public void onDataAvailable() {
                                                throw failure("async-read");
                                            }

                                            public void onAllDataRead() {}

                                            public void onError(Throwable cause) {
                                                throw failure("async-read-error");
                                            }
                                        });
                    });
            bean.addUrlPatterns("/probe/async-read");
            return bean;
        }
    }

    static IllegalStateException failure(String path) {
        return new IllegalStateException(
                path + "-outer-" + SECRET, new RuntimeException(path + "-cause-" + SECRET));
    }

    @RestControllerAdvice
    static class BrokenAdvice {
        @ExceptionHandler(IllegalArgumentException.class)
        String failsToHandle(IllegalArgumentException original) {
            throw failure("advice-handler");
        }
    }

    @RestController
    static class FailureController {
        private static final org.slf4j.Logger LOG =
                LoggerFactory.getLogger("com.diseaseprediction.test_success");

        @GetMapping("/probe/success")
        String success() {
            SUCCESS_TRACE.set(MDC.get("traceId"));
            LOG.info("Request completed");
            return "ok";
        }

        @GetMapping("/probe/controller")
        String controller() {
            CONTROLLER_TRACE.set(MDC.get("traceId"));
            throw failure("controller");
        }

        @GetMapping("/probe/advice")
        String brokenAdvice() {
            throw new IllegalArgumentException(
                    "advice-original-" + SECRET,
                    new RuntimeException("advice-original-cause-" + SECRET));
        }

        @GetMapping("/probe/async")
        Callable<String> async() {
            return () -> {
                throw failure("async");
            };
        }

        @GetMapping("/probe/committed")
        void committed(HttpServletResponse response) throws IOException {
            response.getWriter().write("partial");
            response.flushBuffer();
            throw failure("committed");
        }

        record Body(@Size(max = 3) String name) {}

        @PostMapping("/probe/validation")
        String validate(@Valid @RequestBody Body body) {
            return "ok";
        }
    }

    private static ConfigurableApplicationContext startServer() {
        return startServer(false);
    }

    private static ConfigurableApplicationContext startServer(boolean staticResources) {
        return SpringApplication.run(
                TestApplication.class,
                "--server.port=0",
                "--server.address=127.0.0.1",
                "--server.shutdown=immediate",
                "--management.otlp.metrics.export.enabled=false",
                "--management.tracing.enabled=true",
                "--management.tracing.export.enabled=false",
                "--management.tracing.sampling.probability=1.0",
                "--spring.web.resources.add-mappings=" + staticResources,
                "--logging.level.org.apache.catalina=TRACE",
                "--logging.level.org.apache.coyote.http11.Http11InputBuffer=TRACE",
                "--logging.level.org.apache.tomcat=TRACE",
                "--logging.level.org.springframework.web.servlet.DispatcherServlet=DEBUG");
    }

    private static int port(ConfigurableApplicationContext context) {
        return ((WebServerApplicationContext) context).getWebServer().getPort();
    }

    private static int request(int port, String path) throws Exception {
        HttpRequest request =
                HttpRequest.newBuilder(
                                URI.create(
                                        "http://127.0.0.1:"
                                                + port
                                                + "/probe/"
                                                + path
                                                + "?q="
                                                + SECRET))
                        .header("Authorization", "Bearer " + SECRET)
                        .header(
                                "traceparent",
                                "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01")
                        .timeout(Duration.ofSeconds(10))
                        .GET()
                        .build();
        HttpResponse<java.io.InputStream> response =
                CLIENT.send(request, HttpResponse.BodyHandlers.ofInputStream());
        response.body().close();
        return response.statusCode();
    }

    private static int malformed(int port, String request) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 2000);
            socket.setSoTimeout(3000);
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            String status =
                    new String(socket.getInputStream().readNBytes(12), StandardCharsets.US_ASCII);
            return Integer.parseInt(status.substring(9, 12));
        }
    }

    static class Events extends AppenderBase<ILoggingEvent> {
        final List<ILoggingEvent> records = new CopyOnWriteArrayList<>();

        @Override
        protected void append(ILoggingEvent event) {
            event.prepareForDeferredProcessing();
            records.add(event);
        }
    }

    @Test
    void protectsRealRequestFailuresAndPreservesMdc(CapturedOutput output) throws Exception {
        LoggerContext logs = (LoggerContext) LoggerFactory.getILoggerFactory();
        Logger safe = logs.getLogger("com.diseaseprediction.observability.request_failure");
        Events events = new Events();
        events.setContext(logs);
        events.start();
        try (ConfigurableApplicationContext first = startServer()) {
            safe.addAppender(events);
            assertThat(logs.getTurboFilterList()).anyMatch(SafeTomcatLogFilter.class::isInstance);
            // This must be the first parse failure for this server: Tomcat later rate-limits INFO.
            assertThat(
                            malformed(
                                    port(first),
                                    "GET / HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer "
                                            + SECRET
                                            + "\u0001\r\n\r\n"))
                    .isEqualTo(400);
            assertThat(events.records)
                    .anySatisfy(
                            event -> {
                                assertThat(event.getLevel()).isEqualTo(Level.INFO);
                                assertThat(event.getFormattedMessage())
                                        .contains("type=java.lang.IllegalArgumentException")
                                        .contains("family=tomcat-coyote")
                                        .contains("route=/unmatched")
                                        .doesNotContain(SECRET);
                                assertThat(event.getThrowableProxy()).isNull();
                            });
        } finally {
            safe.detachAppender(events);
        }

        Events secondEvents = new Events();
        secondEvents.setContext(logs);
        secondEvents.start();
        try (ConfigurableApplicationContext second = startServer()) {
            safe.addAppender(secondEvents);
            assertThat(
                            malformed(
                                    port(second),
                                    "B[" + SECRET + "] / HTTP/1.1\r\nHost: localhost\r\n\r\n"))
                    .isEqualTo(400);
            assertThat(secondEvents.records)
                    .anySatisfy(
                            event -> {
                                assertThat(event.getLevel()).isEqualTo(Level.INFO);
                                assertThat(event.getFormattedMessage())
                                        .contains("type=java.lang.IllegalArgumentException")
                                        .contains("family=tomcat-coyote")
                                        .contains("route=/unmatched")
                                        .doesNotContain(SECRET);
                                assertThat(event.getThrowableProxy()).isNull();
                            });

            Logger input = logs.getLogger("org.apache.coyote.http11.Http11InputBuffer");
            Logger dispatcher = logs.getLogger("org.springframework.web.servlet.DispatcherServlet");
            assertThat(input.getEffectiveLevel()).isEqualTo(Level.TRACE);
            assertThat(dispatcher.getEffectiveLevel()).isEqualTo(Level.DEBUG);
            assertThat(input.isTraceEnabled()).isFalse();
            assertThat(dispatcher.isDebugEnabled()).isFalse();
            input.setLevel(Level.TRACE);
            dispatcher.setLevel(Level.TRACE);
            assertThat(input.isTraceEnabled()).isFalse();
            assertThat(dispatcher.isTraceEnabled()).isFalse();

            Logger success = logs.getLogger("com.diseaseprediction.test_success");
            Events successEvents = new Events();
            successEvents.setContext(logs);
            successEvents.start();
            success.addAppender(successEvents);
            try {
                assertThat(request(port(second), "success")).isEqualTo(200);
                assertThat(SUCCESS_TRACE.get()).matches("[0-9a-f]{32}");
                assertThat(successEvents.records)
                        .singleElement()
                        .satisfies(
                                event ->
                                        assertThat(event.getMDCPropertyMap())
                                                .containsEntry("traceId", SUCCESS_TRACE.get()));
                assertThat(output.getAll()).contains("trace_id=" + SUCCESS_TRACE.get() + " ");
            } finally {
                success.detachAppender(successEvents);
            }
            int beforeController = secondEvents.records.size();
            assertThat(request(port(second), "controller")).isEqualTo(500);
            assertThat(CONTROLLER_TRACE.get()).as("Sampled controller MDC").matches("[0-9a-f]{32}");
            assertThat(secondEvents.records.subList(beforeController, secondEvents.records.size()))
                    .as("The observation has closed before Tomcat logs the failure")
                    .anySatisfy(
                            event ->
                                    assertThat(event.getMDCPropertyMap())
                                            .doesNotContainKey("traceId"));
            assertThat(request(port(second), "filter")).isEqualTo(500);
            int beforeAdvice = secondEvents.records.size();
            assertThat(request(port(second), "advice")).isEqualTo(500);
            assertThat(secondEvents.records.subList(beforeAdvice, secondEvents.records.size()))
                    .anySatisfy(
                            event -> {
                                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                                assertThat(event.getFormattedMessage())
                                        .contains("type=java.lang.IllegalStateException");
                                assertThat(event.getThrowableProxy()).isNull();
                            });
            int beforeMissing = secondEvents.records.size();
            assertThat(request(port(second), "missing-" + SECRET)).isEqualTo(404);
            assertThat(secondEvents.records.subList(beforeMissing, secondEvents.records.size()))
                    .anySatisfy(
                            event -> {
                                assertThat(event.getLevel()).isEqualTo(Level.INFO);
                                assertThat(event.getFormattedMessage())
                                        .contains("category=message_suppressed")
                                        .contains("route=/unmatched")
                                        .contains("status=404")
                                        .doesNotContain(SECRET);
                                assertThat(event.getThrowableProxy()).isNull();
                            });
            assertThat(request(port(second), "async")).isEqualTo(500);
            int beforeAsyncRead = secondEvents.records.size();
            HttpRequest asyncRead =
                    HttpRequest.newBuilder(
                                    URI.create(
                                            "http://127.0.0.1:"
                                                    + port(second)
                                                    + "/probe/async-read"))
                            .timeout(Duration.ofSeconds(5))
                            .POST(HttpRequest.BodyPublishers.ofString(SECRET))
                            .build();
            AtomicInteger adapterCalls = new AtomicInteger();
            TurboFilter adapterObserver =
                    new TurboFilter() {
                        @Override
                        public FilterReply decide(
                                Marker marker,
                                Logger logger,
                                Level level,
                                String message,
                                Object[] arguments,
                                Throwable throwable) {
                            if (logger.getName()
                                            .equals("org.apache.catalina.connector.CoyoteAdapter")
                                    && message != null) {
                                adapterCalls.incrementAndGet();
                            }
                            return FilterReply.NEUTRAL;
                        }
                    };
            adapterObserver.start();
            logs.getTurboFilterList().add(0, adapterObserver);
            try {
                // This non-blocking read failure closes the connection before HTTP headers.
                assertThatThrownBy(
                                () ->
                                        CLIENT.send(
                                                asyncRead, HttpResponse.BodyHandlers.discarding()))
                        .isInstanceOf(IOException.class);
            } finally {
                logs.getTurboFilterList().remove(adapterObserver);
            }
            assertThat(adapterCalls).hasPositiveValue();
            assertThat(secondEvents.records.subList(beforeAsyncRead, secondEvents.records.size()))
                    .anySatisfy(
                            event -> {
                                assertThat(event.getLevel()).isEqualTo(Level.ERROR);
                                assertThat(event.getFormattedMessage())
                                        .contains("type=java.lang.IllegalStateException");
                            });
            assertThat(request(port(second), "committed")).isEqualTo(200);
            assertThat(request(port(second), "listener")).isEqualTo(200);
            HttpRequest invalid =
                    HttpRequest.newBuilder(
                                    URI.create(
                                            "http://127.0.0.1:"
                                                    + port(second)
                                                    + "/probe/validation"))
                            .header("Content-Type", "application/json")
                            .timeout(Duration.ofSeconds(10))
                            .POST(
                                    HttpRequest.BodyPublishers.ofString(
                                            "{\"name\":\"" + SECRET + "\"}"))
                            .build();
            assertThat(CLIENT.send(invalid, HttpResponse.BodyHandlers.discarding()).statusCode())
                    .isEqualTo(400);
            assertThat(secondEvents.records)
                    .anySatisfy(
                            event -> {
                                assertThat(event.getLevel()).isEqualTo(Level.INFO);
                                assertThat(event.getFormattedMessage())
                                        .contains("Framework event family=spring-web")
                                        .contains("method=POST")
                                        .contains("route=/unmatched")
                                        .contains("status=400")
                                        .contains("category=message_suppressed")
                                        .doesNotContain(SECRET);
                                assertThat(event.getThrowableProxy()).isNull();
                            });
            assertThat(secondEvents.records)
                    .anySatisfy(
                            event -> {
                                assertThat(event.getFormattedMessage())
                                        .contains(
                                                "type=java.lang.IllegalStateException location=com.diseaseprediction.observability.SafeRequestLoggingIntegrationTest");
                                assertThat(event.getThrowableProxy()).isNull();
                            });

            // These categories may preformat rejected paths or multipart data, with no Throwable.
            for (String category :
                    new String[] {
                        "org.springframework.web.servlet.resource.PathResourceResolver",
                        "org.springframework.web.servlet.resource.ResourceHandlerUtils",
                        "org.apache.catalina.connector.Request",
                        "org.springframework.web.servlet.DispatcherServlet"
                    }) {
                Logger source = logs.getLogger(category);
                Events raw = new Events();
                raw.setContext(logs);
                raw.start();
                source.addAppender(raw);
                int before = secondEvents.records.size();
                try {
                    source.warn("rejected {}", SECRET);
                } finally {
                    source.detachAppender(raw);
                }
                assertThat(raw.records).isEmpty();
                assertThat(secondEvents.records).hasSize(before + 1);
                assertThat(secondEvents.records.get(before).getFormattedMessage())
                        .contains(
                                "Framework event family="
                                        + (category.startsWith("org.springframework.web.")
                                                ? "spring-web"
                                                : "tomcat-catalina"))
                        .contains("method=unknown")
                        .contains("route=/unmatched")
                        .contains("status=unknown")
                        .contains("category=message_suppressed")
                        .doesNotContain(SECRET);
                assertThat(secondEvents.records.get(before).getLevel())
                        .isEqualTo(
                                category.equals(
                                                        "org.springframework.web.servlet.resource.PathResourceResolver")
                                                || category.equals(
                                                        "org.springframework.web.servlet.resource.ResourceHandlerUtils")
                                        ? Level.INFO
                                        : Level.WARN);
                if (category.equals(
                        "org.springframework.web.servlet.resource.PathResourceResolver")) {
                    source.error("resource failure {}", SECRET);
                    assertThat(secondEvents.records).hasSize(before + 2);
                    assertThat(secondEvents.records.get(before + 1).getLevel())
                            .isEqualTo(Level.ERROR);
                } else if (category.equals("org.springframework.web.servlet.DispatcherServlet")) {
                    source.error("framework failure {}", SECRET);
                    assertThat(secondEvents.records).hasSize(before + 2);
                    assertThat(secondEvents.records.get(before + 1).getLevel())
                            .isEqualTo(Level.ERROR);
                }
            }

            Logger disabled = logs.getLogger("org.apache.catalina.connector.Request");
            Level previousLevel = disabled.getLevel();
            disabled.setLevel(Level.OFF);
            int beforeDisabled = secondEvents.records.size();
            try {
                disabled.error("disabled " + SECRET, failure("disabled"));
            } finally {
                disabled.setLevel(previousLevel);
            }
            assertThat(secondEvents.records).hasSize(beforeDisabled);

            // Capture a logging event at the original category to prove the whole formatted
            // message and throwable are suppressed while correlation stays on the replacement.
            Logger original = logs.getLogger("org.apache.catalina.core.ContainerBase.test");
            Events denied = new Events();
            denied.setContext(logs);
            denied.start();
            original.addAppender(denied);
            MDC.put("traceId", "0123456789abcdef0123456789abcdef");
            MDC.put("spanId", "0123456789abcdef");
            MDC.put("enduser.pseudo.id", "usr_0123456789abcdef0123456789abcdef");
            MDC.put("untrusted", SECRET);
            try {
                original.error("raw " + SECRET, failure("one"));
                original.error("raw {}", SECRET, failure("mdc"));
                original.error("raw {} {}", SECRET, "another", failure("varargs"));
                java.util.logging.Logger.getLogger(original.getName())
                        .log(java.util.logging.Level.SEVERE, "jul raw " + SECRET, failure("jul"));
                assertThat(MDC.get("untrusted")).isEqualTo(SECRET);
                MDC.put("traceId", SECRET);
                int beforeInvalid = secondEvents.records.size();
                original.error("invalid trace " + SECRET, failure("invalid"));
                assertThat(MDC.get("traceId")).isEqualTo(SECRET);
                assertThat(secondEvents.records).hasSize(beforeInvalid + 1);
                assertThat(secondEvents.records.get(beforeInvalid).getMDCPropertyMap())
                        .containsOnlyKeys("enduser.pseudo.id")
                        .containsEntry("enduser.pseudo.id", "usr_0123456789abcdef0123456789abcdef");
                MDC.put("traceId", "00000000000000000000000000000000");
                int beforeZero = secondEvents.records.size();
                original.error("zero trace " + SECRET, failure("zero"));
                assertThat(secondEvents.records).hasSize(beforeZero + 1);
                assertThat(secondEvents.records.get(beforeZero).getMDCPropertyMap())
                        .containsOnlyKeys("enduser.pseudo.id")
                        .containsEntry("enduser.pseudo.id", "usr_0123456789abcdef0123456789abcdef");
                MDC.put("traceId", "0123456789abcdef0123456789abcdef");
                MDC.put("enduser.pseudo.id", SECRET);
                int beforeInvalidActor = secondEvents.records.size();
                original.error("invalid actor " + SECRET, failure("invalid-actor"));
                assertThat(secondEvents.records).hasSize(beforeInvalidActor + 1);
                assertThat(secondEvents.records.get(beforeInvalidActor).getMDCPropertyMap())
                        .containsEntry("traceId", "0123456789abcdef0123456789abcdef")
                        .containsEntry("spanId", "0123456789abcdef")
                        .doesNotContainKey("enduser.pseudo.id");
                assertThat(MDC.get("enduser.pseudo.id")).isEqualTo(SECRET);
            } finally {
                MDC.clear();
                original.detachAppender(denied);
            }
            assertThat(denied.records).isEmpty();
            assertThat(secondEvents.records)
                    .filteredOn(
                            event ->
                                    "0123456789abcdef0123456789abcdef"
                                            .equals(event.getMDCPropertyMap().get("traceId")))
                    .hasSizeGreaterThanOrEqualTo(4);
            assertThat(secondEvents.records)
                    .anySatisfy(
                            event -> {
                                assertThat(event.getMDCPropertyMap())
                                        .containsEntry(
                                                "traceId", "0123456789abcdef0123456789abcdef")
                                        .containsEntry("spanId", "0123456789abcdef")
                                        .containsEntry(
                                                "enduser.pseudo.id",
                                                "usr_0123456789abcdef0123456789abcdef")
                                        .doesNotContainKey("untrusted");
                                assertThat(event.getFormattedMessage()).doesNotContain(SECRET);
                                assertThat(event.getThrowableProxy()).isNull();
                            });
        } finally {
            safe.detachAppender(secondEvents);
        }

        Events resourceEvents = new Events();
        resourceEvents.setContext(logs);
        resourceEvents.start();
        try (ConfigurableApplicationContext resources = startServer(true)) {
            safe.addAppender(resourceEvents);
            assertThat(request(port(resources), "private-WEB-INF-" + SECRET)).isEqualTo(404);
            assertThat(resourceEvents.records)
                    .anySatisfy(
                            event -> {
                                assertThat(event.getLevel()).isEqualTo(Level.INFO);
                                assertThat(event.getFormattedMessage())
                                        .contains("category=message_suppressed");
                            });
        } finally {
            safe.detachAppender(resourceEvents);
        }
        assertThat(output.getAll()).doesNotContain(SECRET);
    }
}
