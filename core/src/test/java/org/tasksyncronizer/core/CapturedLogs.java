package org.tasksyncronizer.core;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * The lines one class logs while an action runs, at every level.
 *
 * <p>Log levels are the deployment's only observability contract — nothing in
 * the artifact creates a {@code MeterRegistry} — so which line lands at INFO is
 * a behaviour a test holds, not a detail. The test backend keeps the root at
 * WARN ({@code logback-test.xml}), so the logger is opened to DEBUG for the
 * duration of the action and put back afterwards.
 */
public final class CapturedLogs {

    private CapturedLogs() {
    }

    public static List<ILoggingEvent> of(Class<?> source, Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(source);
        Level before = logger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.DEBUG);
        try {
            action.run();
        } finally {
            logger.setLevel(before);
            logger.detachAppender(appender);
        }
        return appender.list;
    }
}
