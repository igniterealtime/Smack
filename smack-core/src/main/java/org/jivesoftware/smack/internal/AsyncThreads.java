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
package org.jivesoftware.smack.internal;

import java.util.Iterator;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.jivesoftware.smack.util.AsyncThreadFactory;

/**
 * Creates the threads for asynchronous operations, using the {@link AsyncThreadFactory} found via the Service Provider
 * Interface (SPI), if there is one.
 */
public final class AsyncThreads {

    private static final Logger LOGGER = Logger.getLogger(AsyncThreads.class.getName());

    /**
     * Limits how many failures to load a factory are tolerated, as nothing guarantees that the iterator of the service
     * loader makes progress if it fails.
     */
    private static final int MAX_LOAD_FAILURES = 16;

    private static final AsyncThreadFactory FACTORY = findFactory(
                    // Like in SmackXmlParser, the class loader of Smack is tried first, as the context class loader
                    // depends on the thread which happens to be the first one to use Smack.
                    AsyncThreads.class.getClassLoader(),
                    Thread.currentThread().getContextClassLoader());

    static {
        if (FACTORY != null) {
            // The factory is used as soon as it is in the class path. Therefore, let the user know about it.
            LOGGER.info("Using the threads of " + FACTORY.getClass().getName() + " for asynchronous operations");
        }
    }

    private AsyncThreads() {
    }

    /**
     * Check if the threads are created by an {@link AsyncThreadFactory}. Those threads should not be pooled.
     *
     * @return <code>true</code> if there is a factory.
     */
    public static boolean isFactoryAvailable() {
        return FACTORY != null;
    }

    /**
     * Create a new daemon thread, without starting it.
     *
     * @param runnable the runnable to run.
     * @return the thread.
     */
    public static Thread newThread(Runnable runnable) {
        if (FACTORY != null) {
            return FACTORY.newThread(runnable);
        }

        Thread thread = new Thread(runnable);
        thread.setDaemon(true);
        return thread;
    }

    static AsyncThreadFactory findFactory(ClassLoader... classLoaders) {
        for (ClassLoader classLoader : classLoaders) {
            Iterator<AsyncThreadFactory> iterator = ServiceLoader.load(AsyncThreadFactory.class, classLoader).iterator();
            int failures = 0;
            while (failures < MAX_LOAD_FAILURES) {
                try {
                    if (!iterator.hasNext()) {
                        break;
                    }
                    AsyncThreadFactory factory = iterator.next();
                    if (factory.isAvailable()) {
                        return factory;
                    }
                } catch (ServiceConfigurationError | LinkageError e) {
                    // This is expected if the factory requires a newer platform than the current one, for example if
                    // smack-virtual-threads is in the class path of Java 17.
                    failures++;
                    LOGGER.log(Level.FINE, "Ignoring thread factory that can not be loaded", e);
                }
            }
        }
        return null;
    }
}
