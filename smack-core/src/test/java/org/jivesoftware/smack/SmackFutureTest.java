/*
 *
 * Copyright 2017 Florian Schmaus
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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.LockSupport;

import org.jivesoftware.smack.SmackFuture.InternalProcessStanzaSmackFuture;
import org.jivesoftware.smack.SmackFuture.InternalSmackFuture;
import org.jivesoftware.smack.SmackFuture.SimpleInternalProcessStanzaSmackFuture;
import org.jivesoftware.smack.packet.Stanza;

import org.junit.Test;

public class SmackFutureTest {

    @Test
    public void simpleSmackFutureSuccessTest() throws InterruptedException, ExecutionException {
        InternalProcessStanzaSmackFuture<Boolean, Exception> future = new SimpleInternalProcessStanzaSmackFuture<Boolean, Exception>() {
            @Override
            protected void handleStanza(Stanza stanza) {
                setResult(true);
            }
        };

        future.processStanza(null);

        assertTrue(future.get());
    }

    @Test(expected = TimeoutException.class)
    public void simpleSmackFutureTimeoutTest() throws InterruptedException, ExecutionException, TimeoutException {
        InternalProcessStanzaSmackFuture<Boolean, Exception> future = new SimpleInternalProcessStanzaSmackFuture<Boolean, Exception>() {
            @Override
            protected void handleStanza(Stanza stanza) {
            }
        };

        future.get(5, TimeUnit.SECONDS);
    }

    @Test
    public void timedGetReturnsAvailableResult() throws InterruptedException, ExecutionException, TimeoutException {
        SmackFuture<String, IOException> future = SmackFuture.from("result");

        assertEquals("result", future.get(5, TimeUnit.SECONDS));
        // The result has to be returned even if there is no time to wait for it.
        assertEquals("result", future.get(0, TimeUnit.SECONDS));
    }

    @Test(timeout = 60 * 1000)
    public void timedGetWaitsForResult() throws InterruptedException, ExecutionException, TimeoutException {
        InternalSmackFuture<String, IOException> future = new InternalSmackFuture<>();
        Thread thread = setResultOnceWaiting(future, Thread.currentThread());

        assertEquals("result", future.get(30, TimeUnit.SECONDS));
        thread.join();
    }

    /**
     * The deadline must not overflow, as otherwise the future would not wait at all.
     *
     * @throws InterruptedException if the thread was interrupted.
     * @throws ExecutionException if the future failed.
     * @throws TimeoutException if the future did not wait for its result.
     */
    @Test(timeout = 60 * 1000)
    public void timedGetWaitsForResultWithMaximumTimeout() throws InterruptedException, ExecutionException, TimeoutException {
        InternalSmackFuture<String, IOException> future = new InternalSmackFuture<>();
        Thread thread = setResultOnceWaiting(future, Thread.currentThread());

        assertEquals("result", future.get(Long.MAX_VALUE, TimeUnit.DAYS));
        thread.join();
    }

    @Test
    public void timedGetThrowsExecutionException() {
        InternalSmackFuture<String, IOException> future = new InternalSmackFuture<>();
        IOException exception = new IOException("Deliberately set by test");
        future.setException(exception);

        ExecutionException executionException = assertThrows(ExecutionException.class, () -> future.get(5, TimeUnit.SECONDS));
        assertSame(exception, executionException.getCause());
    }

    @Test
    public void getThrowsCancellationException() {
        InternalSmackFuture<String, IOException> future = new InternalSmackFuture<>();
        assertTrue(future.cancel(true));

        assertThrows(CancellationException.class, () -> future.get(5, TimeUnit.SECONDS));

        // For example because the reply is received after the future was cancelled.
        future.setResult("late result");
        assertThrows(CancellationException.class, () -> future.get(5, TimeUnit.SECONDS));
        assertThrows(CancellationException.class, future::get);
    }

    @Test(timeout = 60 * 1000)
    public void timedGetDoesNotWaitWithNegativeTimeout() {
        InternalSmackFuture<String, IOException> future = new InternalSmackFuture<>();

        assertThrows(TimeoutException.class, () -> future.get(-1, TimeUnit.SECONDS));
        assertThrows(TimeoutException.class, () -> future.get(Long.MIN_VALUE, TimeUnit.NANOSECONDS));
    }

    @Test(timeout = 60 * 1000)
    public void timedGetWaitsUntilTimeout() {
        InternalSmackFuture<String, IOException> future = new InternalSmackFuture<>();

        // Not a multiple of a millisecond, to ensure that the remaining time is not rounded down to zero, which would mean
        // to wait forever.
        final long timeoutNanos = TimeUnit.MILLISECONDS.toNanos(100) + 1;
        final long start = System.nanoTime();
        assertThrows(TimeoutException.class, () -> future.get(timeoutNanos, TimeUnit.NANOSECONDS));
        final long waited = System.nanoTime() - start;

        assertTrue("Only waited " + waited + " ns", waited >= timeoutNanos);
    }

    /**
     * Sets the result of the future once the given thread waits for it.
     *
     * @param future the future.
     * @param waitingThread the thread that is going to wait for the result of the future.
     * @return the thread which sets the result.
     */
    private static Thread setResultOnceWaiting(InternalSmackFuture<String, IOException> future, Thread waitingThread) {
        Thread thread = new Thread(() -> {
            while (waitingThread.getState() != Thread.State.TIMED_WAITING) {
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
            }
            future.setResult("result");
        });
        thread.setDaemon(true);
        thread.start();
        return thread;
    }
}
