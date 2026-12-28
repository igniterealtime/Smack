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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.jivesoftware.smack.SmackException.NoResponseException;
import org.jivesoftware.smack.SmackException.OutgoingQueueFullException;
import org.jivesoftware.smack.filter.StanzaFilter;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.jxmpp.jid.JidTestUtil;

@Timeout(60)
public class SendAsyncTest extends SmackTestSuite {

    private static final class FullQueueConnection extends DummyConnection {
        private final OutgoingQueueFullException exception = new OutgoingQueueFullException();

        @Override
        protected void sendNonBlockingInternal(TopLevelStreamElement element) throws OutgoingQueueFullException {
            throw exception;
        }
    }

    /**
     * If the stanza could not be sent, then this is the final result. It must not be replaced once the timeout occurs.
     *
     * @throws InterruptedException if the thread was interrupted.
     */
    @Test
    public void failureToSendIsFinalResult() throws InterruptedException {
        FullQueueConnection connection = connect(new FullQueueConnection());

        final long timeoutMillis = 200;
        final AtomicInteger filterInvocations = new AtomicInteger();
        Message message = createMessage();
        SmackFuture<Message, Exception> future = connection.sendAsync(message, stanza -> {
            filterInvocations.incrementAndGet();
            return true;
        }, timeoutMillis);

        assertSame(connection.exception, future.getExceptionIfAvailable());

        // The listener for the reply must not be left behind.
        connection.processStanza(createMessage());
        assertEquals(0, filterInvocations.get());

        Thread.sleep(3 * timeoutMillis);
        assertSame(connection.exception, future.getExceptionIfAvailable());
        assertNull(future.getIfAvailable());
    }

    /**
     * The future must also be completed if the timeout occurs immediately.
     */
    @Test
    public void futureIsCompletedIfTimeoutOccursImmediately() {
        DummyConnection connection = new DummyConnection() {
            @Override
            public ListenerHandle addAsyncStanzaListener(StanzaListener listener, StanzaFilter filter) {
                // Ensures that the timeout would occur before the listener is added if it was already scheduled.
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                return super.addAsyncStanzaListener(listener, filter);
            }
        };
        SmackFuture<Message, Exception> future = connect(connection).sendAsync(createMessage(), stanza -> false, 0);

        ExecutionException exception = assertThrows(ExecutionException.class, () -> future.get(10, TimeUnit.SECONDS));
        assertEquals(NoResponseException.class, exception.getCause().getClass());
    }

    private static <C extends DummyConnection> C connect(C connection) {
        try {
            connection.connect();
            connection.login();
        } catch (SmackException | IOException | XMPPException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
        return connection;
    }

    private static Message createMessage() {
        return StanzaBuilder.buildMessage()
                        .from(JidTestUtil.FULL_JID_1_RESOURCE_1)
                        .to(JidTestUtil.BARE_JID_1)
                        .build();
    }
}
