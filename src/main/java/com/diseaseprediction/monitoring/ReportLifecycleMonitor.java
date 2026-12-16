package com.diseaseprediction.monitoring;

import com.diseaseprediction.domain.enums.ReportStatus;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Checks the report protocol using the state observed at each domain operation. */
public final class ReportLifecycleMonitor {

    private static final Logger log = LoggerFactory.getLogger(ReportLifecycleMonitor.class);

    private ReportLifecycleMonitor() {}

    public enum Operation {
        SEND,
        OPEN,
        REVIEW,
        HAND_OVER,
        RETURN_TO_DRAFT
    }

    /**
     * The next state for each legal pair of operation and current state. A null result denotes a
     * forbidden operation.
     */
    private static ReportStatus nextStatus(Operation operation, ReportStatus current) {
        return switch (operation) {
            case SEND -> current == ReportStatus.DRAFT ? ReportStatus.SENT : null;
            case OPEN ->
                    switch (current) {
                        case DRAFT -> null;
                        case SENT -> ReportStatus.OPENED;
                        case OPENED, REVIEWED -> current;
                    };
            case REVIEW -> current == ReportStatus.DRAFT ? null : ReportStatus.REVIEWED;
            case HAND_OVER, RETURN_TO_DRAFT ->
                    switch (current) {
                        case DRAFT, REVIEWED -> null;
                        case SENT, OPENED ->
                                operation == Operation.HAND_OVER
                                        ? ReportStatus.SENT
                                        : ReportStatus.DRAFT;
                    };
        };
    }

    /** Observe the attempt before the domain operation runs. */
    public static Transition before(Operation operation, ReportStatus current) {
        ReportStatus expected = nextStatus(operation, current);
        if (expected == null) {
            log.warn("MOP report.lifecycle violation: operation={} from={}", operation, current);
        }
        return new Transition(operation, current, expected);
    }

    /** Observe the resulting state after a normal return from the domain operation. */
    public record Transition(Operation operation, ReportStatus from, ReportStatus expected) {
        public void afterReturning(ReportStatus actual) {
            if (expected == null) {
                return;
            }
            if (actual == expected) {
                log.debug(
                        "MOP report.lifecycle validated: operation={} from={} to={}",
                        operation,
                        from,
                        actual);
            } else {
                log.warn(
                        "MOP report.lifecycle violation: operation={} from={} expected={} actual={}",
                        operation,
                        from,
                        expected,
                        actual);
            }
        }
    }
}
