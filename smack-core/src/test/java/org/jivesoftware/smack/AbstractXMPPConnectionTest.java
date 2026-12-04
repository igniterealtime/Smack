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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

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

    private static void awaitBlocked(Thread thread) throws InterruptedException {
        final long deadline = System.currentTimeMillis() + 5000;
        while (thread.getState() != Thread.State.BLOCKED) {
            if (System.currentTimeMillis() > deadline) {
                fail("Thread " + thread + " did not block");
            }
            Thread.sleep(10);
        }
    }

    private static final class TestConnection extends DummyConnection {

        private final List<String> events = Collections.synchronizedList(new ArrayList<>());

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
