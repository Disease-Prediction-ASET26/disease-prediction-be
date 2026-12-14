package com.diseaseprediction.observability;

import java.util.regex.Pattern;

/** Fixed, content-free details for a failure that can otherwise contain request data. */
public final class SafeExceptionDetails {
    private static final Pattern CLASS_NAME = Pattern.compile("[A-Za-z0-9_$.]{1,160}");
    private static final String APP_PREFIX = "com.diseaseprediction.";

    private SafeExceptionDetails() {}

    public static String type(Throwable failure) {
        if (failure == null) {
            return "unknown";
        }
        String name = failure.getClass().getName();
        return CLASS_NAME.matcher(name).matches() ? name : "unknown";
    }

    /** Keep only the first application class and source line, never a message or file path. */
    public static String location(Throwable failure) {
        try {
            for (StackTraceElement frame : failure.getStackTrace()) {
                String name = frame.getClassName();
                if (name.startsWith(APP_PREFIX)
                        && CLASS_NAME.matcher(name).matches()
                        && frame.getLineNumber() > 0) {
                    return name + ":" + frame.getLineNumber();
                }
            }
        } catch (RuntimeException ignored) {
            // A custom Throwable must not break the failure-handling path.
        }
        return "unknown";
    }
}
