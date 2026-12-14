package com.diseaseprediction.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;

import org.junit.jupiter.api.Test;

class SafeTomcatLoggingInstallerTest {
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
