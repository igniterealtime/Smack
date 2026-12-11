/*
 *
 * Copyright 2026 Florian Schmaus
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jivesoftware.smack.test.util;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Counts the log records a logger publishes, to assert that something is, or is not, logged. Use it in a
 * try-with-resources statement.
 * <p>
 * Until the counter is closed, the level of the logger is set to the minimum level of the counter. Hence what is
 * counted does not depend on the configuration of java.util.logging.
 * </p>
 */
public final class LogRecordCounter extends Handler implements AutoCloseable {

    private final Logger logger;
    private final Level minimumLevel;
    private final Level level;
    private final boolean useParentHandlers;
    private final List<LogRecord> records = new ArrayList<>();

    private LogRecordCounter(Logger logger, Level minimumLevel) {
        this.logger = logger;
        this.minimumLevel = minimumLevel;
        // The level may be null, in which case the logger inherits the level of its parent.
        this.level = logger.getLevel();
        this.useParentHandlers = logger.getUseParentHandlers();
    }

    /**
     * Attach a new counter to the logger of the given class, which is assumed to be named after the class. Until the
     * counter is closed, the records of this logger are not passed on to the handlers of its parent loggers, so that
     * tests which provoke many records do not flood the test output.
     *
     * @param clazz the class whose logger to attach to.
     * @param minimumLevel the minimum level of the records to count.
     * @return the attached counter.
     */
    public static LogRecordCounter attachTo(Class<?> clazz, Level minimumLevel) {
        Logger logger = Logger.getLogger(clazz.getName());
        LogRecordCounter logRecordCounter = new LogRecordCounter(logger, minimumLevel);
        logger.setUseParentHandlers(false);
        logger.setLevel(minimumLevel);
        logger.addHandler(logRecordCounter);
        return logRecordCounter;
    }

    @Override
    public synchronized void publish(LogRecord record) {
        if (record.getLevel().intValue() < minimumLevel.intValue()) {
            return;
        }
        records.add(record);
    }

    /**
     * Get the number of records counted so far.
     *
     * @return the number of records.
     */
    public synchronized int getCount() {
        return records.size();
    }

    /**
     * Get the records counted so far.
     *
     * @return a copy of the list of records.
     */
    public synchronized List<LogRecord> getRecords() {
        return new ArrayList<>(records);
    }

    @Override
    public void flush() {
    }

    @Override
    public void close() {
        logger.removeHandler(this);
        logger.setLevel(level);
        logger.setUseParentHandlers(useParentHandlers);
    }
}
