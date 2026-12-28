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
package org.jivesoftware.smack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Pipe;
import java.nio.channels.SelectionKey;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

public class SmackReactorTest {

    /**
     * An error which is thrown by a channel selected callback must not terminate the reactor thread which performed
     * the callback, as the reactor threads also serve the other channels.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void errorThrownByChannelSelectedCallbackDoesNotTerminateReactorThread() throws Exception {
        // More callbacks than the reactor has threads, so that no thread was left if an error terminated its thread.
        final int throwingCallbacks = 4;

        // Use a reactor of our own, and not the one which is shared by all connections.
        SmackReactor reactor = new SmackReactor("SmackReactorTest");
        Pipe pipe = Pipe.open();
        try {
            pipe.source().configureBlocking(false);

            AtomicInteger callbackCount = new AtomicInteger();
            BlockingQueue<Integer> performedCallbacks = new LinkedBlockingQueue<>();
            SelectionKey selectionKey = reactor.registerWithSelector(pipe.source(), SelectionKey.OP_READ,
                            (channel, key) -> {
                                int callback = callbackCount.incrementAndGet();
                                performedCallbacks.add(callback);
                                if (callback <= throwingCallbacks) {
                                    throw new AssertionError("Deliberately thrown by test");
                                }
                            });

            // The callbacks do not read this byte, hence the channel is selected whenever its selection key has the
            // read interest.
            pipe.sink().write(ByteBuffer.wrap(new byte[] { 1 }));

            for (int expectedCallback = 1; expectedCallback <= throwingCallbacks + 1; expectedCallback++) {
                Integer callback = performedCallbacks.poll(30, TimeUnit.SECONDS);
                assertEquals(expectedCallback, callback, "The reactor did not perform the callback");

                // The reactor cleared the interest ops of the selection key before it performed the callback.
                reactor.setInterestOps(selectionKey, SelectionKey.OP_READ);
            }
        } finally {
            pipe.sink().close();
            pipe.source().close();
        }
    }

    /**
     * Surplus reactor threads have to terminate even if the reactor is idle, and the remaining ones must still perform the
     * channel selected callbacks and the scheduled actions.
     *
     * @throws InterruptedException if the thread was interrupted.
     * @throws IOException if an I/O error occurred.
     */
    @Test
    public void reactorThreadCountCanBeChanged() throws InterruptedException, IOException {
        // The threads of the reactor never terminate, hence use a unique name in case the test is repeated.
        final String reactorName = "reactorThreadCountCanBeChanged-" + System.nanoTime();
        SmackReactor reactor = new SmackReactor(reactorName);

        for (int reactorThreadCount : new int[] { 8, 2, 3, 3, 16, 5, 2 }) {
            reactor.setReactorThreadCount(reactorThreadCount);

            awaitReactorThreadCount(reactorName, reactorThreadCount);
            assertReactorIsOperational(reactor);
        }

        // Do not wait for the reactor threads to start or terminate in between.
        for (int i = 0; i < 100; i++) {
            reactor.setReactorThreadCount(10);
            reactor.setReactorThreadCount(4);
        }
        awaitReactorThreadCount(reactorName, 4);
        assertReactorIsOperational(reactor);
        // Ensure that no further thread terminates.
        assertEquals(4, countReactorThreads(reactorName));
    }

    /**
     * A reactor thread that terminates because of an exception must be taken into account when the number of threads is
     * reduced at the same time. Otherwise too many threads would terminate.
     *
     * @throws InterruptedException if the thread was interrupted.
     * @throws IOException if an I/O error occurred.
     */
    @Test
    public void threadTerminatedByExceptionIsNotCountedTwice() throws InterruptedException, IOException {
        final String reactorName = "threadTerminatedByExceptionIsNotCountedTwice-" + System.nanoTime();
        SmackReactor reactor = new SmackReactor(reactorName);
        reactor.setReactorThreadCount(4);

        // Occupy all threads, so that none of them can terminate before the exceptions are thrown.
        final int throwingActions = 2;
        CountDownLatch actionsRunning = new CountDownLatch(throwingActions);
        CountDownLatch continueActions = new CountDownLatch(1);
        for (int i = 0; i < throwingActions; i++) {
            reactor.schedule(() -> {
                actionsRunning.countDown();
                try {
                    continueActions.await();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                throw new IllegalStateException("Deliberately thrown by test, please ignore");
            }, 0, TimeUnit.MILLISECONDS, ScheduledAction.Kind.NonBlocking);
        }
        Pipe[] pipes = new Pipe[2];
        try {
            assertTrue(actionsRunning.await(30, TimeUnit.SECONDS));
            for (int i = 0; i < pipes.length; i++) {
                CountDownLatch callbackRunning = new CountDownLatch(1);
                pipes[i] = Pipe.open();
                pipes[i].source().configureBlocking(false);
                reactor.registerWithSelector(pipes[i].source(), SelectionKey.OP_READ, (channel, key) -> {
                    callbackRunning.countDown();
                    try {
                        // Let the threads of the throwing actions terminate first.
                        awaitReactorThreadCount(reactorName, 2);
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                });
                pipes[i].sink().write(ByteBuffer.wrap(new byte[] { 1 }));
                // Do not continue before the callback is running, as a single thread may otherwise perform both callbacks.
                assertTrue(callbackRunning.await(30, TimeUnit.SECONDS));
            }

            reactor.setReactorThreadCount(2);
            continueActions.countDown();

            awaitReactorThreadCount(reactorName, 2);
            assertReactorIsOperational(reactor);
            assertEquals(2, countReactorThreads(reactorName));
        } finally {
            continueActions.countDown();
            for (Pipe pipe : pipes) {
                if (pipe != null) {
                    pipe.sink().close();
                    pipe.source().close();
                }
            }
        }
    }

    private static void assertReactorIsOperational(SmackReactor reactor) throws InterruptedException, IOException {
        // More than there are reactor threads.
        final int count = 32;
        CountDownLatch latch = new CountDownLatch(2 * count);
        for (int i = 0; i < count; i++) {
            reactor.schedule(latch::countDown, i, TimeUnit.MILLISECONDS, ScheduledAction.Kind.NonBlocking);
        }

        Pipe[] pipes = new Pipe[count];
        try {
            for (int i = 0; i < count; i++) {
                pipes[i] = Pipe.open();
                pipes[i].source().configureBlocking(false);
                reactor.registerWithSelector(pipes[i].source(), SelectionKey.OP_READ, (channel, key) -> latch.countDown());
                pipes[i].sink().write(ByteBuffer.wrap(new byte[] { 1 }));
            }
            assertTrue(latch.await(30, TimeUnit.SECONDS), latch.getCount() + " callbacks and actions were not performed");
        } finally {
            for (Pipe pipe : pipes) {
                if (pipe != null) {
                    pipe.sink().close();
                    pipe.source().close();
                }
            }
        }
    }

    private static void awaitReactorThreadCount(String reactorName, int expected) throws InterruptedException {
        final long start = System.nanoTime();
        while (countReactorThreads(reactorName) != expected
                        && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10)) {
            Thread.sleep(5);
        }
        assertEquals(expected, countReactorThreads(reactorName));
    }

    private static long countReactorThreads(String reactorName) {
        return Thread.getAllStackTraces().keySet().stream()
                        .filter(thread -> thread.getName().startsWith("Smack " + reactorName + " "))
                        .count();
    }
}
