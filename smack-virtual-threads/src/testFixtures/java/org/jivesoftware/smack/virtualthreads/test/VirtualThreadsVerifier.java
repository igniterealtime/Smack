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
package org.jivesoftware.smack.virtualthreads.test;

import org.jivesoftware.smack.internal.AsyncThreads;
import org.jivesoftware.smack.test.util.ThreadTestUtil;

import org.junit.platform.launcher.LauncherSession;
import org.junit.platform.launcher.LauncherSessionListener;

/**
 * Ensures that the tests which are run by 'testVirtualThreads' really use virtual threads. Otherwise they would silently
 * test the same as 'test'.
 */
public final class VirtualThreadsVerifier implements LauncherSessionListener {

    @Override
    public void launcherSessionOpened(LauncherSession session) {
        Thread thread = AsyncThreads.newThread(() -> { });
        if (!thread.isVirtual() || !ThreadTestUtil.isTracked(thread)) {
            throw new IllegalStateException("Smack does not use tracked virtual threads, but " + thread);
        }
    }
}
