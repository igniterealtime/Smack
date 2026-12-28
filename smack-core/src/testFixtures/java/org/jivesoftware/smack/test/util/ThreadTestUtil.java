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

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Lets tests find all threads, no matter if Smack uses platform or virtual threads.
 */
public final class ThreadTestUtil {

    private static final Set<Thread> TRACKED_THREADS = Collections.synchronizedSet(
                    Collections.newSetFromMap(new WeakHashMap<>()));

    private ThreadTestUtil() {
    }

    /**
     * Track a thread that Java does not list, because it is a virtual one.
     *
     * @param thread the thread to track.
     */
    public static void track(Thread thread) {
        TRACKED_THREADS.add(thread);
    }

    public static boolean isTracked(Thread thread) {
        return TRACKED_THREADS.contains(thread);
    }

    /**
     * Get all live platform threads and all tracked threads.
     *
     * @return the threads.
     */
    public static Set<Thread> getAllThreads() {
        Set<Thread> threads = new HashSet<>(Thread.getAllStackTraces().keySet());
        synchronized (TRACKED_THREADS) {
            threads.addAll(TRACKED_THREADS);
        }
        return threads;
    }
}
