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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ServiceLoader;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.jivesoftware.smack.AbstractXMPPConnection;
import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.filter.StanzaTypeFilter;
import org.jivesoftware.smack.internal.AsyncThreads;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.Async;
import org.jivesoftware.smack.util.AsyncThreadFactory;

import org.junit.jupiter.api.Test;
import org.jxmpp.jid.JidTestUtil;

/**
 * The tests are run with Java versions that use virtual threads, and with ones that do not.
 */
public class VirtualThreadFactoryTest extends SmackTestSuite {

    static final boolean VIRTUAL_THREADS_EXPECTED = Runtime.version().feature() >= 24;

    @Test
    public void isFoundViaServiceLoader() {
        AsyncThreadFactory factory = ServiceLoader.load(AsyncThreadFactory.class).findFirst().orElseThrow();
        assertInstanceOf(VirtualThreadFactory.class, factory);
        assertEquals(VIRTUAL_THREADS_EXPECTED, factory.isAvailable());
        assertEquals(VIRTUAL_THREADS_EXPECTED, AsyncThreads.isFactoryAvailable());
    }

    @Test
    public void requiresJava24() {
        assertFalse(VirtualThreadFactory.isAvailable(21, null));
        assertFalse(VirtualThreadFactory.isAvailable(23, null));
        assertFalse(VirtualThreadFactory.isAvailable(23, "true"));
        assertTrue(VirtualThreadFactory.isAvailable(24, null));
        assertTrue(VirtualThreadFactory.isAvailable(25, "true"));
    }

    @Test
    public void canBeDisabled() {
        assertFalse(VirtualThreadFactory.isAvailable(25, "false"));
    }

    @Test
    public void createsUnstartedNamedVirtualThreads() {
        VirtualThreadFactory factory = new VirtualThreadFactory();
        Thread thread = factory.newThread(() -> { });
        assertTrue(thread.isVirtual());
        assertEquals(Thread.State.NEW, thread.getState());
        assertEquals("Smack Virtual Thread #0", thread.getName());
        assertEquals("Smack Virtual Thread #1", factory.newThread(() -> { }).getName());
    }

    @Test
    public void asyncUsesVirtualThreads() throws InterruptedException, ExecutionException, TimeoutException {
        CompletableFuture<Thread> usedThread = new CompletableFuture<>();
        Thread thread = Async.go(() -> usedThread.complete(Thread.currentThread()), "name");
        assertSame(thread, usedThread.get(30, TimeUnit.SECONDS));
        assertEquals("name", thread.getName());
        assertEquals(VIRTUAL_THREADS_EXPECTED, thread.isVirtual());
    }

    @Test
    public void listenersAreInvokedByVirtualThreads() throws InterruptedException, ExecutionException, TimeoutException {
        DummyConnection connection = DummyConnection.newConnectedDummyConnection();
        CompletableFuture<Thread> asyncListenerThread = new CompletableFuture<>();
        connection.addAsyncStanzaListener(stanza -> asyncListenerThread.complete(Thread.currentThread()),
                        StanzaTypeFilter.MESSAGE);
        CompletableFuture<Thread> syncListenerThread = new CompletableFuture<>();
        connection.addSyncStanzaListener(stanza -> syncListenerThread.complete(Thread.currentThread()),
                        StanzaTypeFilter.MESSAGE);

        connection.processStanza(StanzaBuilder.buildMessage().from(JidTestUtil.FULL_JID_1_RESOURCE_1).build());

        assertEquals(VIRTUAL_THREADS_EXPECTED, asyncListenerThread.get(30, TimeUnit.SECONDS).isVirtual());
        assertEquals(VIRTUAL_THREADS_EXPECTED, syncListenerThread.get(30, TimeUnit.SECONDS).isVirtual());
    }

    /**
     * Uncaught exceptions must still be reported.
     *
     * @throws InterruptedException if the thread was interrupted.
     * @throws ExecutionException if the exception could not be determined.
     * @throws TimeoutException if the exception was not logged.
     */
    @Test
    public void uncaughtExceptionsAreLogged() throws InterruptedException, ExecutionException, TimeoutException {
        AssertionError error = new AssertionError("Deliberately thrown by test, please ignore");
        CompletableFuture<Throwable> loggedThrowable = new CompletableFuture<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                Throwable thrown = record.getThrown();
                // Other tests may cause records too.
                if (thrown != null && error.getMessage().equals(thrown.getMessage())) {
                    loggedThrowable.complete(thrown);
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        Logger logger = Logger.getLogger(AbstractXMPPConnection.class.getName());
        logger.addHandler(handler);
        try {
            DummyConnection connection = DummyConnection.newConnectedDummyConnection();
            connection.addAsyncStanzaListener(stanza -> {
                throw error;
            }, StanzaTypeFilter.MESSAGE);
            connection.processStanza(StanzaBuilder.buildMessage().from(JidTestUtil.FULL_JID_1_RESOURCE_1).build());

            assertSame(error, loggedThrowable.get(30, TimeUnit.SECONDS));
        } finally {
            logger.removeHandler(handler);
        }
    }
}
