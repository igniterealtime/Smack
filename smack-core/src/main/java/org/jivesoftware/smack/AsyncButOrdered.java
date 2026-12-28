/*
 *
 * Copyright 2018-2019 Florian Schmaus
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
package org.jivesoftware.smack;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.Executor;

/**
 * Helper class to perform an operation asynchronous but keeping the order in respect to a given key.
 * <p>
 * A typical use pattern for this helper class consists of callbacks for an abstract entity where the order of callbacks
 * matters, which eventually call user code in form of listeners. Since the order the callbacks matters, you need to use
 * synchronous connection listeners. But if those listeners would invoke the user provided listeners, and if those user
 * provided listeners would take a long time to complete, or even worse, block, then Smack's total progress is stalled,
 * since synchronous connection listeners are invoked from the main event loop.
 * </p>
 * <p>
 * It is common for those situations that the order of callbacks is not globally important, but only important in
 * respect to an particular entity. Take chat state notifications (CSN) for example: Assume there are two contacts which
 * send you CSNs. If a contact sends you first 'active' and then 'inactive, it is crucial that first the listener is
 * called with 'active' and afterwards with 'inactive'. But if there is another contact is sending 'composing' followed
 * by 'paused', then it is also important that the listeners are invoked in the correct order, but the order in which
 * the listeners for those two contacts are invoked does not matter.
 * </p>
 * <p>
 * Using this helper class, one would call {@link #performAsyncButOrdered(Object, Runnable)} which the remote contacts
 * JID as first argument and a {@link Runnable} invoking the user listeners as second. This class guarantees that
 * runnables of subsequent invocations are always executed after the runnables of previous invocations using the same
 * key.
 * </p>
 *
 * @param <K> the type of the key
 * @since 4.3
 */
public class AsyncButOrdered<K> {

    /**
     * The pending runnables for a given key. The mapping of a key is removed by its handler once there are no more pending
     * runnables. The map, and the values in it, must only be accessed while holding the monitor of the map.
     */
    private final Map<K, PendingRunnables> pendingRunnables = new HashMap<>();

    private static final class PendingRunnables {
        private final Queue<Runnable> queue = new ArrayDeque<>();

        /**
         * The handler which is responsible for the queue. Only <code>null</code> if the handler could not be scheduled. In
         * this case, the next invocation of {@link AsyncButOrdered#performAsyncButOrdered(Object, Runnable)} tries again.
         */
        private Runnable handler;
    }

    private final Executor executor;

    public AsyncButOrdered() {
        this(null);
    }

    public AsyncButOrdered(Executor executor) {
        this.executor = executor;
    }

    @SuppressWarnings("ReferenceEquality")
    private void scheduleHandler(Handler handler) {
        boolean scheduled = false;
        try {
            if (executor == null) {
                AbstractXMPPConnection.asyncGo(handler);
            } else {
                executor.execute(handler);
            }
            scheduled = true;
        } finally {
            if (!scheduled) {
                synchronized (pendingRunnables) {
                    // If the executor runs the handler in the calling thread, then the exception may also be the one of a
                    // runnable. In this case, there is already another handler, or none is required any more.
                    if (handler.pending.handler == handler) {
                        handler.pending.handler = null;
                    }
                }
            }
        }
    }

    /**
     * Invoke the given {@link Runnable} asynchronous but ordered in respect to the given key.
     *
     * @param key the key deriving the order
     * @param runnable the {@link Runnable} to run
     * @return true if a new thread was created
     */
    public boolean performAsyncButOrdered(K key, Runnable runnable) {
        Handler newHandler;
        synchronized (pendingRunnables) {
            PendingRunnables pending = pendingRunnables.computeIfAbsent(key, k -> new PendingRunnables());
            pending.queue.add(runnable);
            if (pending.handler != null) {
                // There is already a handler working on that queue.
                return false;
            }

            // Note that this has to be done before scheduling the handler.
            newHandler = new Handler(pending, key);
            pending.handler = newHandler;
        }

        scheduleHandler(newHandler);
        return true;
    }

    public Executor asExecutorFor(final K key) {
        return new Executor() {
            @Override
            public void execute(Runnable runnable) {
                performAsyncButOrdered(key, runnable);
            }
        };
    }

    private class Handler implements Runnable {
        private final PendingRunnables pending;
        private final K key;

        Handler(PendingRunnables pending, K key) {
            this.pending = pending;
            this.key = key;
        }

        @SuppressWarnings("ReferenceEquality")
        @Override
        public void run() {
            while (true) {
                Runnable runnable;
                synchronized (pendingRunnables) {
                    if (pending.handler == null) {
                        // The executor threw, but it runs this handler nevertheless.
                        pending.handler = this;
                    } else if (pending.handler != this) {
                        // Like above, but there is already another handler, and there must only be one at a time.
                        return;
                    }

                    runnable = pending.queue.poll();
                    if (runnable == null) {
                        // The queue is empty, stop this handler.
                        pendingRunnables.remove(key, pending);
                        return;
                    }
                }

                try {
                    runnable.run();
                } catch (Throwable t) {
                    // The run() method threw, this handler thread is going to terminate because of that. We create
                    // a new handler to continue working on the queue while throwing the throwable so that the
                    // executor can handle it.
                    Handler newHandler = new Handler(pending, key);
                    synchronized (pendingRunnables) {
                        pending.handler = newHandler;
                    }
                    try {
                        scheduleHandler(newHandler);
                    } catch (RuntimeException | Error e) {
                        t.addSuppressed(e);
                    }
                    throw t;
                }
            }
        }
    }
}
