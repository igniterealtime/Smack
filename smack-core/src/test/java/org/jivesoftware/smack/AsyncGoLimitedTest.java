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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import org.jivesoftware.smack.filter.StanzaTypeFilter;
import org.jivesoftware.smack.iqrequest.AbstractIqRequestHandler;
import org.jivesoftware.smack.iqrequest.IQRequestHandler;
import org.jivesoftware.smack.packet.IQ;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.Stanza;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.packet.TestIQ;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.jxmpp.jid.JidTestUtil;

// A broken test would otherwise block forever.
@Timeout(60)
public class AsyncGoLimitedTest extends SmackTestSuite {

    private static final String ELEMENT = "query";
    private static final String NAMESPACE = "urn:example:test";

    /**
     * How long to wait for the response to an IQ request, in seconds.
     */
    private static final int RESPONSE_TIMEOUT_SECONDS = 5;

    /**
     * A limited async runnable which throws must not keep its slot. Otherwise, once as many runnables threw as there
     * are slots, no limited async runnable would be executed any more. Here the runnable is the one which invokes an
     * asynchronous IQ request handler.
     */
    @Test
    public void slotIsReleasedIfIqRequestHandlerThrows() {
        DummyConnection connection = DummyConnection.newConnectedDummyConnection();
        // With a single slot, the second request is only handled if the first one released its slot.
        connection.setMaxAsyncOperations(1);

        final AtomicInteger handlerInvocations = new AtomicInteger();
        connection.registerIQRequestHandler(
                        new AbstractIqRequestHandler(ELEMENT, NAMESPACE, IQ.Type.get, IQRequestHandler.Mode.async) {
            @Override
            public IQ handleIQRequest(IQ iqRequest) {
                if (handlerInvocations.incrementAndGet() == 1) {
                    throw new IllegalStateException("Deliberately thrown by test, please ignore");
                }
                return IQ.createResultIQ(iqRequest);
            }
        });

        connection.processStanza(createRequest("first"));
        connection.processStanza(createRequest("second"));

        IQ response = nextSentIq(connection);
        // The handler threw while it handled the first request, hence only the second one is answered.
        assertEquals("second", response.getStanzaId());
        assertEquals(IQ.Type.result, response.getType());
        assertEquals(JidTestUtil.FULL_JID_1_RESOURCE_1, response.getTo());
        assertEquals(2, handlerInvocations.get());
    }

    /**
     * An asynchronous stanza listener may wait for the reply to an asynchronous request. This must also work if such
     * listeners occupy all slots, as otherwise the reply is only processed after they gave up waiting for it.
     *
     * @throws InterruptedException if the thread was interrupted.
     * @throws ExecutionException if the listener did not receive the reply.
     * @throws TimeoutException if the listener did not finish.
     */
    @Test
    public void replyIsProcessedIfAllSlotsAreOccupied() throws InterruptedException, ExecutionException, TimeoutException {
        DummyConnection connection = DummyConnection.newConnectedDummyConnection();
        connection.setReplyTimeout(TimeUnit.SECONDS.toMillis(RESPONSE_TIMEOUT_SECONDS));
        connection.setMaxAsyncOperations(1);

        final CompletableFuture<IQ> replyReceivedByListener = new CompletableFuture<>();
        connection.addAsyncStanzaListener(stanza -> {
            TestIQ request = new TestIQ(ELEMENT, NAMESPACE);
            request.setTo(JidTestUtil.FULL_JID_1_RESOURCE_1);
            try {
                replyReceivedByListener.complete(connection.sendIqRequestAsync(request).getOrThrow());
            } catch (InterruptedException e) {
                throw e;
            } catch (Exception e) {
                replyReceivedByListener.completeExceptionally(e);
            }
        }, StanzaTypeFilter.MESSAGE);
        // The thread that processes the received stanzas waits for the listeners of this kind.
        final AtomicInteger receivedPresences = new AtomicInteger();
        connection.addStanzaListener(stanza -> receivedPresences.incrementAndGet(), StanzaTypeFilter.PRESENCE);

        Message message = StanzaBuilder.buildMessage().from(JidTestUtil.FULL_JID_1_RESOURCE_1).build();
        connection.processStanza(message);
        IQ request = nextSentIq(connection);

        // The listener now occupies the only slot. Receive a further stanza before the reply.
        connection.processStanza(StanzaBuilder.buildPresence().from(JidTestUtil.FULL_JID_1_RESOURCE_1).build());
        assertEquals(1, receivedPresences.get());

        IQ reply = IQ.createResultIQ(request);
        connection.processStanza(reply);

        assertEquals(reply, replyReceivedByListener.get(2 * RESPONSE_TIMEOUT_SECONDS, TimeUnit.SECONDS));
    }

    /**
     * Deferred listener invocations have to be started if the limit is raised, and not only once another one finished.
     *
     * @throws InterruptedException if the thread was interrupted.
     */
    @Test
    public void deferredRunnablesAreStartedIfLimitIsRaised() throws InterruptedException {
        BlockingListener listener = new BlockingListener();
        DummyConnection connection = createConnectionWithDeferredRunnables(listener, 1, 5);
        try {
            connection.setMaxAsyncOperations(3);
            listener.awaitStarted(3);

            connection.setMaxAsyncOperations(100);
            listener.awaitStarted(5);
        } finally {
            listener.finish(5);
        }
    }

    /**
     * Lowering the limit must also have an effect while there are deferred listener invocations.
     *
     * @throws InterruptedException if the thread was interrupted.
     */
    @Test
    public void limitCanBeLoweredWhileThereAreDeferredRunnables() throws InterruptedException {
        final int messages = 10;
        BlockingListener listener = new BlockingListener();
        DummyConnection connection = createConnectionWithDeferredRunnables(listener, 4, messages);
        try {
            connection.setMaxAsyncOperations(1);
            // Three of the four running ones have to finish before the next one may start.
            listener.finish(3);
            listener.awaitRunning(1);
            assertEquals(4, listener.started.get());

            for (int started = 5; started <= messages; started++) {
                listener.finish(1);
                listener.awaitStarted(started);
                assertTrue(listener.running.get() <= 1);
            }
        } finally {
            listener.finish(messages);
        }
    }

    private static DummyConnection createConnectionWithDeferredRunnables(BlockingListener listener, int limit,
                    int messages) throws InterruptedException {
        DummyConnection connection = DummyConnection.newConnectedDummyConnection();
        connection.setMaxAsyncOperations(limit);
        connection.addAsyncStanzaListener(listener, StanzaTypeFilter.MESSAGE);
        for (int i = 0; i < messages; i++) {
            connection.processStanza(StanzaBuilder.buildMessage().from(JidTestUtil.FULL_JID_1_RESOURCE_1).build());
        }
        listener.awaitStarted(limit);
        return connection;
    }

    private static final class BlockingListener implements StanzaListener {
        private final Semaphore mayFinish = new Semaphore(0);
        private final AtomicInteger started = new AtomicInteger();
        private final AtomicInteger running = new AtomicInteger();

        @Override
        public void processStanza(Stanza stanza) throws InterruptedException {
            running.incrementAndGet();
            started.incrementAndGet();
            mayFinish.acquire();
            running.decrementAndGet();
        }

        private void finish(int count) {
            mayFinish.release(count);
        }

        private void awaitStarted(int expected) throws InterruptedException {
            await(started, expected);
        }

        private void awaitRunning(int expected) throws InterruptedException {
            await(running, expected);
        }

        private static void await(AtomicInteger counter, int expected) throws InterruptedException {
            final long start = System.nanoTime();
            while (counter.get() != expected && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10)) {
                Thread.sleep(5);
            }
            assertEquals(expected, counter.get());
        }
    }

    private static IQ createRequest(String stanzaId) {
        TestIQ request = new TestIQ(ELEMENT, NAMESPACE);
        request.setStanzaId(stanzaId);
        request.setFrom(JidTestUtil.FULL_JID_1_RESOURCE_1);
        return request;
    }

    /**
     * Returns the next IQ the connection sent, ignoring the other stanzas, for example the initial presence.
     *
     * @param connection the connection.
     * @return the next sent IQ.
     */
    private static IQ nextSentIq(DummyConnection connection) {
        TopLevelStreamElement element;
        do {
            element = connection.getSentPacket(RESPONSE_TIMEOUT_SECONDS);
            assertNotNull(element, "The connection sent no IQ within " + RESPONSE_TIMEOUT_SECONDS + " seconds");
        } while (!(element instanceof IQ));
        return (IQ) element;
    }
}
