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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.jivesoftware.smack.SmackException.AlreadyConnectedException;
import org.jivesoftware.smack.SmackException.NotConnectedException;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

// A broken test would otherwise block forever.
@Timeout(60)
public class AbstractXMPPConnectionTest extends SmackTestSuite {

    /**
     * A thread which reports a connection error requires the monitor of the connection to shut the connection down.
     * If connect() is invoked while such a thread is still waiting for the monitor, then connect() has to let this
     * thread finish first. Otherwise the thread would shut down the new connection later on. And, as it still holds
     * the locks it acquired while it processed the previous connection, connect() would deadlock if it requires one of
     * those locks.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void connectWaitsForPendingConnectionErrorNotification() throws Exception {
        final TestConnection connection = new TestConnection();
        connection.connect();
        connection.events.clear();

        final Thread notifyingThread = new Thread(() -> connection.notifyConnectionError(new IOException("Test")));
        synchronized (connection) {
            notifyingThread.start();
            // The thread can not shut down the connection, since we hold the monitor of the connection.
            awaitBlocked(notifyingThread);
            assertTrue(connection.events.isEmpty());

            connection.connect();
        }

        notifyingThread.join(5000);
        assertFalse(notifyingThread.isAlive(), "The thread which reported the connection error did not return");
        // The connection error was handled before the connection got connected again.
        assertEquals(Arrays.asList("instantShutdown", "connectInternal"), connection.events);
        assertTrue(connection.isConnected());
    }

    /**
     * If the previous connection is still being processed, then connect() waits until this is finished, and it
     * releases the monitor of the connection while it waits, as the processing thread may require it.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void connectWaitsUntilPreviousConnectionIsNoLongerProcessed() throws Exception {
        final TestConnection connection = new TestConnection();
        // The reply timeout bounds the wait, it must not elapse during this test.
        connection.setReplyTimeout(120_000);
        connection.previousConnectionStillProcessed = true;

        FutureTask<Void> connect = new FutureTask<>(() -> {
            connection.connect();
            return null;
        });
        Thread connectThread = new Thread(connect);
        connectThread.setDaemon(true);
        connectThread.start();
        awaitState(connectThread, Thread.State.TIMED_WAITING);
        assertTrue(connection.events.isEmpty());

        // The thread which finishes the processing is able to acquire the monitor of the connection.
        FutureTask<Void> finishProcessing = new FutureTask<>(() -> {
            synchronized (connection) {
                connection.previousConnectionStillProcessed = false;
            }
            return null;
        });
        Thread processingThread = new Thread(finishProcessing);
        processingThread.setDaemon(true);
        processingThread.start();
        finishProcessing.get(5, TimeUnit.SECONDS);

        connect.get(5, TimeUnit.SECONDS);
        assertEquals(Arrays.asList("connectInternal"), connection.events);
        assertTrue(connection.isConnected());
    }

    /**
     * connect() only waits for what is still being processed if the connection is not connected. Otherwise the
     * caller is told right away that the connection is already connected.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void connectDoesNotWaitIfAlreadyConnected() throws Exception {
        final TestConnection connection = new TestConnection();
        connection.connect();
        connection.setReplyTimeout(200);
        connection.previousConnectionStillProcessed = true;

        assertThrows(AlreadyConnectedException.class, () -> connection.connect());
    }

    /**
     * If the previous connection is still being processed after the reply timeout, then connect() fails, without
     * having changed anything, so that it is possible to connect later on.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void connectFailsIfPreviousConnectionIsStillProcessed() throws Exception {
        final TestConnection connection = new TestConnection();
        connection.setReplyTimeout(200);
        connection.previousConnectionStillProcessed = true;

        assertThrows(IOException.class, () -> connection.connect());
        assertTrue(connection.events.isEmpty());
        assertFalse(connection.isConnected());

        connection.previousConnectionStillProcessed = false;
        connection.connect();
        assertEquals(Arrays.asList("connectInternal"), connection.events);
        assertTrue(connection.isConnected());
    }

    /**
     * A listener that throws because the connection was lost must not prevent that the listeners after it get the stanza.
     *
     * @throws InterruptedException if the test is interrupted.
     */
    @Test
    public void notConnectedExceptionDoesNotAffectOtherSyncListeners() throws InterruptedException {
        final TestConnection connection = new TestConnection();
        final Message message = StanzaBuilder.buildMessage().build();
        final CountDownLatch received = new CountDownLatch(1);

        connection.addSyncStanzaListener(stanza -> {
            throw new NotConnectedException();
        }, stanza -> stanza == message);
        connection.addSyncStanzaListener(stanza -> received.countDown(), stanza -> stanza == message);
        connection.processStanza(message);

        assertTrue(received.await(10, TimeUnit.SECONDS), "The second listener did not get the stanza");
    }

    private static void awaitBlocked(Thread thread) throws InterruptedException {
        awaitState(thread, Thread.State.BLOCKED);
    }

    private static void awaitState(Thread thread, Thread.State state) throws InterruptedException {
        final long deadline = System.currentTimeMillis() + 5000;
        while (thread.getState() != state) {
            if (System.currentTimeMillis() > deadline) {
                fail("Thread " + thread + " did not reach the state " + state);
            }
            Thread.sleep(10);
        }
    }

    private static final class TestConnection extends DummyConnection {

        private final List<String> events = Collections.synchronizedList(new ArrayList<>());

        private volatile boolean previousConnectionStillProcessed;

        @Override
        protected boolean isPreviousConnectionStillProcessed() {
            return previousConnectionStillProcessed;
        }

        @Override
        protected void connectInternal() {
            events.add("connectInternal");
            super.connectInternal();
        }

        @Override
        public synchronized void instantShutdown() {
            events.add("instantShutdown");
            connected = false;
        }
    }
}
