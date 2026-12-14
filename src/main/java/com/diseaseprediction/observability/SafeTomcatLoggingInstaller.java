package com.diseaseprediction.observability;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggerContextListener;

import org.slf4j.LoggerFactory;
import org.slf4j.bridge.SLF4JBridgeHandler;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.boot.context.logging.LoggingApplicationListener;
import org.springframework.context.ApplicationListener;
import org.springframework.core.Ordered;

/** Install after Boot configures Logback and before the embedded server starts. */
public final class SafeTomcatLoggingInstaller
        implements ApplicationListener<ApplicationEnvironmentPreparedEvent>, Ordered {
    @Override
    public int getOrder() {
        return LoggingApplicationListener.DEFAULT_ORDER + 1;
    }

    @Override
    public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
        if (!(LoggerFactory.getILoggerFactory() instanceof LoggerContext context)) {
            throw new IllegalStateException("Request log protection requires Logback");
        }
        requireJulBridge();
        if (context.getCopyOfListenerList().stream().noneMatch(ResetListener.class::isInstance)) {
            context.addListener(new ResetListener());
        }
        installFilter(context);
    }

    static void requireJulBridge() {
        java.util.logging.LogManager manager = java.util.logging.LogManager.getLogManager();
        if (manager.getClass() != java.util.logging.LogManager.class
                || System.getProperty("java.util.logging.config.file") != null
                || System.getProperty("java.util.logging.config.class") != null) {
            throw new IllegalStateException(
                    "Request log protection requires the default JUL configuration");
        }
        java.util.logging.Logger root = manager.getLogger("");
        java.util.logging.Handler[] handlers = root.getHandlers();
        if (handlers.length != 1 || !(handlers[0] instanceof SLF4JBridgeHandler)) {
            throw new IllegalStateException(
                    "Request log protection requires the JUL to SLF4J bridge");
        }
        for (String name :
                new String[] {
                    "org",
                    "org.apache",
                    "org.apache.catalina",
                    "org.apache.coyote",
                    "org.apache.tomcat"
                }) {
            java.util.logging.Logger logger = java.util.logging.Logger.getLogger(name);
            if (logger.getHandlers().length != 0 || !logger.getUseParentHandlers()) {
                throw new IllegalStateException(
                        "Request log protection requires bridged server loggers");
            }
        }
        java.util.Enumeration<String> names =
                java.util.logging.LogManager.getLogManager().getLoggerNames();
        while (names.hasMoreElements()) {
            String name = names.nextElement();
            if (name.startsWith("org.apache.catalina.")
                    || name.startsWith("org.apache.coyote.")
                    || name.startsWith("org.apache.tomcat.")) {
                java.util.logging.Logger logger =
                        java.util.logging.LogManager.getLogManager().getLogger(name);
                if (logger != null
                        && (logger.getHandlers().length != 0 || !logger.getUseParentHandlers())) {
                    throw new IllegalStateException(
                            "Request log protection requires bridged server loggers");
                }
            }
        }
    }

    static void installFilter(LoggerContext context) {
        if (context.getTurboFilterList().stream()
                .noneMatch(SafeTomcatLogFilter.class::isInstance)) {
            SafeTomcatLogFilter filter = new SafeTomcatLogFilter();
            filter.setContext(context);
            filter.start();
            // Logback stops at the first ACCEPT; the privacy filter must run before any
            // pre-existing TurboFilter can accept an unsanitized record.
            context.getTurboFilterList().add(0, filter);
        }
    }

    /** Restore protection after a normal Logback reset. Do not reset while requests are active. */
    static final class ResetListener implements LoggerContextListener {
        @Override
        public boolean isResetResistant() {
            return true;
        }

        @Override
        public void onStart(LoggerContext context) {}

        @Override
        public void onReset(LoggerContext context) {
            installFilter(context);
        }

        @Override
        public void onStop(LoggerContext context) {}

        @Override
        public void onLevelChange(Logger logger, Level level) {}
    }
}
