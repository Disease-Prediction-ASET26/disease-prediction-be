package com.diseaseprediction.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.read.ListAppender;
import ch.qos.logback.core.spi.FilterReply;

import org.junit.jupiter.api.Test;
import org.slf4j.Marker;

class SafeTomcatLoggingInstallerTest {
    @Test
    void protectionRunsBeforeAnExistingAcceptingTurboFilter() {
        LoggerContext context = new LoggerContext();
        context.start();
        try {
            TurboFilter acceptsEverything =
                    new TurboFilter() {
                        @Override
                        public FilterReply decide(
                                Marker marker,
                                Logger logger,
                                Level level,
                                String message,
                                Object[] arguments,
                                Throwable failure) {
                            return FilterReply.ACCEPT;
                        }
                    };
            acceptsEverything.start();
            context.addTurboFilter(acceptsEverything);
            SafeTomcatLoggingInstaller.installFilter(context);

            assertThat(context.getTurboFilterList().get(0)).isInstanceOf(SafeTomcatLogFilter.class);
            Logger logger = context.getLogger("org.apache.coyote.http11.Http11InputBuffer");
            logger.setLevel(Level.TRACE);
            assertThat(logger.isTraceEnabled()).isFalse();
            Logger request = context.getLogger("org.apache.catalina.connector.Request");
            ListAppender<ILoggingEvent> original = new ListAppender<>();
            original.start();
            request.addAppender(original);
            request.warn("rejected {}", "synthetic-canary");
            assertThat(original.list).isEmpty();
        } finally {
            context.stop();
        }
    }

    @Test
    void restoresTheFilterAfterACompletedContextReset() {
        LoggerContext context = new LoggerContext();
        context.start();
        try {
            context.addListener(new SafeTomcatLoggingInstaller.ResetListener());
            SafeTomcatLoggingInstaller.installFilter(context);
            Logger logger = context.getLogger("org.apache.coyote.http11.Http11InputBuffer");
            logger.setLevel(Level.TRACE);
            assertThat(logger.isTraceEnabled()).isFalse();

            context.reset();
            logger.setLevel(Level.TRACE);
            assertThat(context.getTurboFilterList())
                    .anyMatch(SafeTomcatLogFilter.class::isInstance);
            assertThat(logger.isTraceEnabled()).isFalse();
        } finally {
            context.stop();
        }
    }

    @Test
    void rejectsAdditionalRawJulHandlers() {
        java.util.logging.Logger root = java.util.logging.LogManager.getLogManager().getLogger("");
        java.util.logging.Handler extra = new java.util.logging.ConsoleHandler();
        root.addHandler(extra);
        try {
            assertThatThrownBy(SafeTomcatLoggingInstaller::requireJulBridge)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("Request log protection requires the JUL to SLF4J bridge");
        } finally {
            root.removeHandler(extra);
            extra.close();
        }
    }

    @Test
    void rejectsConfiguredJulFilesAndClassesBeforeLazyLoggersAreCreated() {
        for (String property :
                new String[] {"java.util.logging.config.file", "java.util.logging.config.class"}) {
            String previous = System.getProperty(property);
            try {
                System.setProperty(property, "private-test-configuration");
                assertThatThrownBy(SafeTomcatLoggingInstaller::requireJulBridge)
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessage(
                                "Request log protection requires the default JUL configuration");
            } finally {
                if (previous == null) {
                    System.clearProperty(property);
                } else {
                    System.setProperty(property, previous);
                }
            }
        }
    }
}
