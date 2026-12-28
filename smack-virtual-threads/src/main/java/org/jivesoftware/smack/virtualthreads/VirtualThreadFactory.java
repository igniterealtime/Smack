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
package org.jivesoftware.smack.virtualthreads;

import java.util.concurrent.ThreadFactory;
import java.util.logging.Logger;

import org.jivesoftware.smack.util.AsyncThreadFactory;

/**
 * Lets Smack use virtual threads for its asynchronous operations. This includes the threads which read from and write to the
 * socket of a <code>XMPPTCPConnection</code>, and the ones that invoke listeners, callbacks and IQ request handlers.
 * <p>
 * This is most useful for applications with many instances of <code>XMPPTCPConnection</code>, or whose listeners often
 * block. An idle <code>ModularXmppClientToServerConnection</code> which uses TCP does not need any threads of its own. The
 * threads of the libraries used for WebSocket connections are not affected.
 * </p>
 * <p>
 * It is used automatically with Java 24 or higher. Older versions of Java can not unmount a virtual thread which blocks while
 * it holds a monitor (<a href="https://openjdk.org/jeps/491">JEP 491</a>). As this is common in Smack, it could stall all
 * virtual threads of the application. Set the system property {@value #ENABLED_PROPERTY} to <code>false</code>, before Smack
 * is used, to use platform threads nevertheless.
 * </p>
 * <h2>What to consider</h2>
 * <ul>
 * <li>Virtual threads are not preempted. Listeners, callbacks and IQ request handlers which perform long computations
 * therefore delay all other virtual threads, including the ones that read from the sockets. Perform such computations in
 * platform threads.</li>
 * <li>Virtual threads which are blocked are not shown by <code>jstack</code>, {@link Thread#getAllStackTraces()} and
 * {@link java.lang.management.ThreadMXBean}. Use <code>jcmd &lt;pid&gt; Thread.dump_to_file &lt;file&gt;</code>
 * instead.</li>
 * <li>This also applies to the threads the application creates with {@link org.jivesoftware.smack.util.Async}.</li>
 * </ul>
 */
public final class VirtualThreadFactory implements AsyncThreadFactory {

    /**
     * The name of the system property to disable the usage of virtual threads.
     */
    public static final String ENABLED_PROPERTY = "smack.virtualThreads";

    static final int MINIMUM_JAVA_VERSION = 24;

    private static final Logger LOGGER = Logger.getLogger(VirtualThreadFactory.class.getName());

    // Only determined once, so that the reason is not logged several times.
    private static final boolean AVAILABLE = isAvailable(Runtime.version().feature(), System.getProperty(ENABLED_PROPERTY));

    private final ThreadFactory threadFactory = Thread.ofVirtual().name("Smack Virtual Thread #", 0).factory();

    static boolean isAvailable(int javaVersion, String enabledProperty) {
        if ("false".equalsIgnoreCase(enabledProperty)) {
            LOGGER.info("Not using virtual threads, because they are disabled by the system property " + ENABLED_PROPERTY);
            return false;
        }

        if (javaVersion < MINIMUM_JAVA_VERSION) {
            LOGGER.info("Not using virtual threads, because this requires Java " + MINIMUM_JAVA_VERSION
                            + " or higher, but this is Java " + javaVersion);
            return false;
        }

        return true;
    }

    @Override
    public boolean isAvailable() {
        return AVAILABLE;
    }

    @Override
    public Thread newThread(Runnable runnable) {
        return threadFactory.newThread(runnable);
    }
}
