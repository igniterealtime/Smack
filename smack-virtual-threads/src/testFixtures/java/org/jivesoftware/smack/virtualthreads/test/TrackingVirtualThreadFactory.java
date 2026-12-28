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

import org.jivesoftware.smack.test.util.ThreadTestUtil;
import org.jivesoftware.smack.util.AsyncThreadFactory;
import org.jivesoftware.smack.virtualthreads.VirtualThreadFactory;

/**
 * Creates the same threads as {@link VirtualThreadFactory}, but lets the tests find them.
 */
public final class TrackingVirtualThreadFactory implements AsyncThreadFactory {

    private final VirtualThreadFactory virtualThreadFactory = new VirtualThreadFactory();

    @Override
    public boolean isAvailable() {
        return virtualThreadFactory.isAvailable();
    }

    @Override
    public Thread newThread(Runnable runnable) {
        Thread thread = virtualThreadFactory.newThread(runnable);
        ThreadTestUtil.track(thread);
        return thread;
    }
}
