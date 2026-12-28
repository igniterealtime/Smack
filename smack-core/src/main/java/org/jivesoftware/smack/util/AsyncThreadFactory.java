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
package org.jivesoftware.smack.util;

import java.util.concurrent.ThreadFactory;

/**
 * Creates the threads Smack uses for its asynchronous operations.
 * <p>
 * This is a Service Provider Interface (SPI). Implementations are looked up via {@link java.util.ServiceLoader}. Smack uses
 * the first one that is available, and platform threads if there is none. It is provided by
 * </p>
 * <ul>
 * <li><code>smack-virtual-threads</code>, which creates virtual threads, for Java 24 or higher.</li>
 * </ul>
 * <p>
 * The threads are used by {@link Async}, and hence also for the threads which read from and write to the socket of a
 * <code>XMPPTCPConnection</code>, and to invoke listeners, callbacks and IQ request handlers. They are not pooled. The
 * threads of {@link org.jivesoftware.smack.SmackReactor} are always platform threads.
 * </p>
 */
public interface AsyncThreadFactory extends ThreadFactory {

    /**
     * Check if this factory can be used on the current platform.
     *
     * @return <code>true</code> if this factory can be used.
     */
    boolean isAvailable();

    /**
     * Create a new thread. The thread must not be started, and it must not prevent the JVM from exiting. Smack may set its
     * name and its uncaught exception handler.
     *
     * @param runnable the runnable to run.
     * @return the thread.
     */
    @Override
    Thread newThread(Runnable runnable);
}
