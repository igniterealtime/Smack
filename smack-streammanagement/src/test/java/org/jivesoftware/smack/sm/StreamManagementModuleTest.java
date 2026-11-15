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
package org.jivesoftware.smack.sm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import javax.net.ssl.SSLSession;

import org.jivesoftware.smack.NonzaCallback.NonzaListener;
import org.jivesoftware.smack.ScheduledAction;
import org.jivesoftware.smack.XMPPException.StreamErrorException;
import org.jivesoftware.smack.XmppInputOutputFilter;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.c2s.XmppClientToServerTransport;
import org.jivesoftware.smack.c2s.internal.ConnectionShutdownHook;
import org.jivesoftware.smack.c2s.internal.IncomingStanzaHook;
import org.jivesoftware.smack.c2s.internal.ModularXmppClientToServerConnectionInternal;
import org.jivesoftware.smack.c2s.internal.OutgoingElementHook;
import org.jivesoftware.smack.fsm.ConnectionStateEvent;
import org.jivesoftware.smack.internal.SmackTlsContext;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.Nonza;
import org.jivesoftware.smack.packet.Stanza;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.packet.StreamClose;
import org.jivesoftware.smack.packet.StreamError;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.sm.StreamManagementException.StreamIdDoesNotMatchException;
import org.jivesoftware.smack.sm.StreamManagementException.StreamManagementCounterError;
import org.jivesoftware.smack.sm.StreamManagementException.StreamManagementNotEnabledException;
import org.jivesoftware.smack.sm.packet.StreamManagement.AckAnswer;
import org.jivesoftware.smack.sm.packet.StreamManagement.AckRequest;
import org.jivesoftware.smack.sm.packet.StreamManagement.Enable;
import org.jivesoftware.smack.sm.packet.StreamManagement.Enabled;
import org.jivesoftware.smack.sm.packet.StreamManagement.Failed;
import org.jivesoftware.smack.sm.packet.StreamManagement.Resume;
import org.jivesoftware.smack.sm.packet.StreamManagement.Resumed;
import org.jivesoftware.smack.sm.predicates.ForEveryStanza;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.xml.XmlPullParser;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jxmpp.jid.EntityFullJid;

/**
 * Tests the stream management bookkeeping of {@link StreamManagementModule}, by driving the hooks and nonza listeners
 * the module registers with the internal connection interface.
 */
public class StreamManagementModuleTest extends SmackTestSuite {

    private static final String SM_ID = "some-long-sm-id";

    private static final long REPLY_TIMEOUT_MILLIS = 5000;

    private TestConnectionInternal connectionInternal;

    private StreamManagementModule module;

    @BeforeEach
    public void createModule() {
        connectionInternal = new TestConnectionInternal();
        StreamManagementModuleDescriptor moduleDescriptor = ModularXmppClientToServerConnectionConfiguration.builder()
                        .with(StreamManagementModuleDescriptor.Builder.class).build();
        module = moduleDescriptor.constructXmppConnectionModule(connectionInternal);
    }

    private static Message message(String id) {
        return StanzaBuilder.buildMessage(id).setBody(id).build();
    }

    /**
     * Perform what the states of the module do in order to enable stream management.
     *
     * @param resume if the stream should be resumable.
     */
    private void enableStreamManagement(boolean resume) throws IOException {
        module.prepareNewStream(true);
        connectionInternal.handOver(new Enable(resume));
        connectionInternal.receive(new Enabled(resume ? SM_ID : null, resume));
        assertTrue(module.isSmEnabled());
    }

    private List<TopLevelStreamElement> handOver(Stanza... stanzas) {
        for (Stanza stanza : stanzas) {
            connectionInternal.handOver(stanza);
        }
        return Arrays.asList(stanzas);
    }

    @Test
    public void stanzasAreTrackedOnceEnableWasSent() throws Exception {
        List<Stanza> acknowledged = new ArrayList<>();
        module.addStanzaAcknowledgedListener(acknowledged::add);

        Message beforeEnable = message("before-enable");
        Message afterEnable = message("after-enable");
        Message afterEnabled = message("after-enabled");

        module.prepareNewStream(true);
        connectionInternal.handOver(beforeEnable);
        connectionInternal.handOver(new Enable(true));
        // The server counts this stanza, as it received it after it received 'enable'.
        connectionInternal.handOver(afterEnable);
        assertFalse(module.isSmEnabled());
        // No acknowledgement is requested before the server confirmed that stream management is enabled.
        assertNull(connectionInternal.pollPriorityElement());

        connectionInternal.receive(new Enabled(SM_ID, true));
        assertTrue(module.isSmEnabled());
        assertTrue(module.isSmResumptionPossible());
        assertEquals(1, connectionInternal.notifyWaitingThreadsCount);

        connectionInternal.handOver(afterEnabled);

        connectionInternal.receive(new AckAnswer(2));
        assertEquals(Arrays.asList(afterEnable, afterEnabled), acknowledged);
    }

    @Test
    public void acknowledgementIsRequestedIfPredicateMatches() throws Exception {
        enableStreamManagement(true);
        module.addRequestAckPredicate(ForEveryStanza.INSTANCE);

        assertFalse(connectionInternal.hasPriorityElement());
        connectionInternal.handOver(message("first"));
        assertTrue(connectionInternal.hasPriorityElement());
        assertSame(AckRequest.INSTANCE, connectionInternal.pollPriorityElement());
        assertFalse(connectionInternal.hasPriorityElement());
        assertNull(connectionInternal.pollPriorityElement());
    }

    @Test
    public void throwingPredicateIsIgnored() throws Exception {
        enableStreamManagement(true);
        module.addRequestAckPredicate(stanza -> {
            throw new IllegalStateException("Thrown by test predicate");
        });
        module.addRequestAckPredicate(ForEveryStanza.INSTANCE);

        connectionInternal.handOver(message("first"));
        assertSame(AckRequest.INSTANCE, connectionInternal.pollPriorityElement());
    }

    @Test
    public void acknowledgementIsRequestedAtHighWaterMark() throws Exception {
        enableStreamManagement(true);
        // No predicate requests an acknowledgement.
        module.removeAllRequestAckPredicates();

        final int highWaterMark = 307;
        for (int i = 1; i < highWaterMark; i++) {
            connectionInternal.handOver(message("message-" + i));
            assertFalse(connectionInternal.hasPriorityElement(), "Unexpected priority element after " + i + " stanzas");
        }
        connectionInternal.handOver(message("message-" + highWaterMark));
        assertSame(AckRequest.INSTANCE, connectionInternal.pollPriorityElement());

        // The acknowledgement is only requested once.
        connectionInternal.handOver(message("message-" + (highWaterMark + 1)));
        assertFalse(connectionInternal.hasPriorityElement());
    }

    @Test
    public void acknowledgementRequestIsAnsweredWithCurrentHandledCount() throws Exception {
        enableStreamManagement(true);

        connectionInternal.incomingStanzaHook.onIncomingStanzaProcessed();
        connectionInternal.incomingStanzaHook.onIncomingStanzaProcessed();
        connectionInternal.receive(AckRequest.INSTANCE);
        assertEquals(1, connectionInternal.notifyAboutNewOutgoingElementsCount);

        // Another stanza and another request are received before the answer could be sent.
        connectionInternal.incomingStanzaHook.onIncomingStanzaProcessed();
        connectionInternal.receive(AckRequest.INSTANCE);

        // Both requests are answered with a single answer, which contains the current number of handled stanzas.
        AckAnswer ackAnswer = assertInstanceOf(AckAnswer.class, connectionInternal.pollPriorityElement());
        assertEquals(3, ackAnswer.getHandledCount());
        assertNull(connectionInternal.pollPriorityElement());
    }

    @Test
    public void handledCountIsResetWhenStreamManagementGetsEnabled() throws Exception {
        // Stanzas which are received before 'enabled' are not counted by the server.
        connectionInternal.incomingStanzaHook.onIncomingStanzaProcessed();
        enableStreamManagement(true);
        connectionInternal.incomingStanzaHook.onIncomingStanzaProcessed();

        module.sendSmAcknowledgement();
        AckAnswer ackAnswer = assertInstanceOf(AckAnswer.class, connectionInternal.pollPriorityElement());
        assertEquals(1, ackAnswer.getHandledCount());
    }

    @Test
    public void acknowledgementCanBeRequestedByUser() throws Exception {
        assertThrows(StreamManagementNotEnabledException.class, () -> module.requestSmAcknowledgement());
        assertThrows(StreamManagementNotEnabledException.class, () -> module.sendSmAcknowledgement());

        enableStreamManagement(true);
        module.requestSmAcknowledgement();
        assertEquals(1, connectionInternal.notifyAboutNewOutgoingElementsCount);
        assertSame(AckRequest.INSTANCE, connectionInternal.pollPriorityElement());
    }

    @Test
    public void stanzaIdAcknowledgedListenerIsInvokedOnce() throws Exception {
        assertThrows(StreamManagementNotEnabledException.class,
                        () -> module.addStanzaIdAcknowledgedListener("first", stanza -> { }));

        enableStreamManagement(true);
        List<Stanza> acknowledged = new ArrayList<>();
        assertNull(module.addStanzaIdAcknowledgedListener("second", acknowledged::add));
        // The removal of the listener was scheduled.
        assertEquals(1, connectionInternal.scheduledCount);

        Message first = message("first");
        Message second = message("second");
        handOver(first, second);
        connectionInternal.receive(new AckAnswer(2));
        assertEquals(Collections.singletonList(second), acknowledged);
        assertNull(module.removeStanzaIdAcknowledgedListener("second"));
    }

    @Test
    public void tooHighHandledCountIsConnectionError() throws Exception {
        enableStreamManagement(true);
        handOver(message("first"));

        // The server acknowledges more stanzas than we sent.
        connectionInternal.receive(new AckAnswer(2));
        assertInstanceOf(StreamManagementCounterError.class, connectionInternal.connectionError);
    }

    @Test
    public void unexpectedNonzasAreIgnored() throws Exception {
        // Those are not the response to a request.
        connectionInternal.receive(new Enabled(SM_ID, true));
        connectionInternal.receive(new Resumed(42, SM_ID));
        connectionInternal.receive(new Failed());
        // Stream management is not enabled.
        connectionInternal.receive(new AckAnswer(42));
        connectionInternal.receive(AckRequest.INSTANCE);

        assertFalse(module.isSmEnabled());
        assertFalse(module.isSmResumptionPossible());
        assertNull(connectionInternal.connectionError);
        assertFalse(connectionInternal.hasPriorityElement());
        assertEquals(0, connectionInternal.notifyWaitingThreadsCount);
    }

    @Test
    public void enabledWithResumeButWithoutIdIsConnectionError() throws Exception {
        module.prepareNewStream(true);
        connectionInternal.handOver(new Enable(true));
        connectionInternal.receive(new Enabled(null, true));

        assertFalse(module.isSmEnabled());
        assertTrue(connectionInternal.connectionError != null);
    }

    @Test
    public void orderlyShutdownSendsFinalAcknowledgementAndEndsSession() throws Exception {
        enableStreamManagement(true);
        handOver(message("first"));
        connectionInternal.incomingStanzaHook.onIncomingStanzaProcessed();

        connectionInternal.connectionShutdownHook.beforeStreamClose();
        AckAnswer ackAnswer = assertInstanceOf(AckAnswer.class, connectionInternal.pollPriorityElement());
        assertEquals(1, ackAnswer.getHandledCount());

        // An acknowledgement request which is received now is no longer answered.
        connectionInternal.receive(AckRequest.INSTANCE);
        assertFalse(connectionInternal.hasPriorityElement());

        connectionInternal.handOver(StreamClose.INSTANCE);
        // Nothing is sent after the closing stream element, even if the user asks for it.
        module.requestSmAcknowledgement();
        assertFalse(connectionInternal.hasPriorityElement());
        assertNull(connectionInternal.pollPriorityElement());

        connectionInternal.connectionShutdownHook.afterDisconnect(false, null, Collections.emptyList());
        assertFalse(module.isSmEnabled());
        assertFalse(module.isSmResumptionPossible());
        assertFalse(module.isDisconnectedButSmResumptionPossible());
        assertFalse(connectionInternal.outgoingElementHook.acceptsElementsWhileDisconnected());

        // The unacknowledged stanza is not sent again on the next stream.
        module.prepareNewStream(true);
        assertFalse(connectionInternal.hasPriorityElement());
    }

    @Test
    public void streamIsResumedAfterInstantShutdown() throws Exception {
        List<Stanza> acknowledged = new ArrayList<>();
        module.addStanzaAcknowledgedListener(acknowledged::add);

        enableStreamManagement(true);
        Message handled = message("handled");
        Message notHandled = message("not-handled");
        Message unsent = message("unsent");
        Message sentWhileDisconnected = message("sent-while-disconnected");

        handOver(handled, notHandled);
        connectionInternal.incomingStanzaHook.onIncomingStanzaProcessed();

        assertFalse(connectionInternal.outgoingElementHook.offerWhileDisconnected(sentWhileDisconnected));

        connectionInternal.connectionShutdownHook.afterDisconnect(true, new IOException("Connection reset"),
                        Arrays.asList(unsent, new Enable(true)));
        assertFalse(module.isSmEnabled());
        assertTrue(module.isSmResumptionPossible());
        assertTrue(module.isDisconnectedButSmResumptionPossible());

        // Stanzas can be sent while the stream is resumable, but not nonzas.
        assertTrue(connectionInternal.outgoingElementHook.acceptsElementsWhileDisconnected());
        assertTrue(connectionInternal.outgoingElementHook.offerWhileDisconnected(sentWhileDisconnected));
        assertFalse(connectionInternal.outgoingElementHook.offerWhileDisconnected(new Enable(true)));

        Resume resume = module.prepareResume();
        assertEquals(1, resume.getHandledCount());
        assertEquals(SM_ID, resume.getPrevId());
        assertFalse(connectionInternal.hasPriorityElement());

        // The server handled the first stanza.
        connectionInternal.receive(new Resumed(1, SM_ID));
        assertTrue(module.isSmEnabled());
        assertFalse(module.isDisconnectedButSmResumptionPossible());
        assertEquals(Collections.singletonList(handled), acknowledged);

        // The other stanzas are sent again, in the order in which they were sent, followed by an acknowledgement
        // request.
        assertSame(notHandled, connectionInternal.pollAndHandOverPriorityElement());
        assertSame(unsent, connectionInternal.pollAndHandOverPriorityElement());
        assertSame(sentWhileDisconnected, connectionInternal.pollAndHandOverPriorityElement());
        assertSame(AckRequest.INSTANCE, connectionInternal.pollAndHandOverPriorityElement());
        assertNull(connectionInternal.pollPriorityElement());

        // The stanzas which were sent again are tracked again.
        connectionInternal.receive(new AckAnswer(4));
        assertEquals(Arrays.asList(handled, notHandled, unsent, sentWhileDisconnected), acknowledged);
        assertNull(connectionInternal.connectionError);
    }

    @Test
    public void resumedWithWrongIdIsConnectionError() throws Exception {
        enableStreamManagement(true);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        module.prepareResume();
        connectionInternal.receive(new Resumed(0, "another-sm-id"));
        assertInstanceOf(StreamIdDoesNotMatchException.class, connectionInternal.connectionError);
        assertFalse(module.isSmEnabled());
    }

    @Test
    public void unacknowledgedStanzasAreSentAgainOnNewStream() throws Exception {
        enableStreamManagement(true);
        Message handled = message("handled");
        Message notHandled = message("not-handled");
        handOver(handled, notHandled);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        // The resumption fails, but the server reports that it handled the first stanza.
        module.prepareResume();
        connectionInternal.receive(new Failed(null, null, 1L));
        assertFalse(module.isSmEnabled());

        // A new stream is established instead, here without stream management.
        module.prepareNewStream(false);
        assertFalse(module.isSmResumptionPossible());
        assertFalse(connectionInternal.hasPriorityElement());
        module.handleStanzasOfPreviousSession();
        assertEquals(1, connectionInternal.notifyAboutNewOutgoingElementsCount);

        assertSame(notHandled, connectionInternal.pollAndHandOverPriorityElement());
        // No acknowledgement is requested, as stream management is not enabled.
        assertNull(connectionInternal.pollPriorityElement());
    }

    @Test
    public void stanzaDroppedListenersAreInvokedInsteadOfSendingAgain() throws Exception {
        List<Stanza> dropped = new ArrayList<>();
        module.addStanzaDroppedListener(dropped::add);

        enableStreamManagement(false);
        Message notHandled = message("not-handled");
        handOver(notHandled);
        // The stream is not resumable.
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());
        assertFalse(module.isSmResumptionPossible());
        assertFalse(module.isDisconnectedButSmResumptionPossible());

        module.prepareNewStream(true);
        module.handleStanzasOfPreviousSession();
        assertEquals(Collections.singletonList(notHandled), dropped);
        assertFalse(connectionInternal.hasPriorityElement());
    }

    @Test
    public void streamErrorEndsSession() throws Exception {
        enableStreamManagement(true);
        handOver(message("first"));

        StreamError streamError = new StreamError(StreamError.Condition.conflict, null, null, null);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, new StreamErrorException(streamError),
                        Collections.emptyList());
        assertFalse(module.isSmResumptionPossible());
        assertFalse(module.isDisconnectedButSmResumptionPossible());

        // The unacknowledged stanza is not sent again.
        module.prepareNewStream(false);
        module.handleStanzasOfPreviousSession();
        assertFalse(connectionInternal.hasPriorityElement());
    }

    @Test
    public void disconnectOfStreamWithoutStreamManagementKeepsSession() throws Exception {
        enableStreamManagement(true);
        Message notHandled = message("not-handled");
        handOver(notHandled);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());
        assertTrue(module.isDisconnectedButSmResumptionPossible());

        // The connection is connected again, but disconnected before the stream could be resumed. This includes an
        // orderly shutdown.
        Message sentWhileReconnecting = message("sent-while-reconnecting");
        connectionInternal.connectionShutdownHook.afterDisconnect(true, new IOException("Connection reset"),
                        Collections.singletonList(sentWhileReconnecting));
        assertTrue(module.isDisconnectedButSmResumptionPossible());
        connectionInternal.connectionShutdownHook.beforeStreamClose();
        connectionInternal.connectionShutdownHook.afterDisconnect(false, null, Collections.emptyList());
        assertTrue(module.isDisconnectedButSmResumptionPossible());

        module.prepareResume();
        connectionInternal.receive(new Resumed(0, SM_ID));
        assertSame(notHandled, connectionInternal.pollAndHandOverPriorityElement());
        assertSame(sentWhileReconnecting, connectionInternal.pollAndHandOverPriorityElement());
    }

    @Test
    public void resumptionIsNotPossibleAfterMaxResumptionTime() throws Exception {
        module.prepareNewStream(true);
        connectionInternal.handOver(new Enable(true));
        // The server allows the stream to be resumed for one second.
        connectionInternal.receive(new Enabled(SM_ID, true, null, 1));
        assertEquals(1, module.getMaxSmResumptionTime());

        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());
        assertTrue(module.isDisconnectedButSmResumptionPossible());

        Thread.sleep(1100);
        assertFalse(module.isSmResumptionPossible());
        assertFalse(module.isDisconnectedButSmResumptionPossible());
        assertFalse(connectionInternal.outgoingElementHook.offerWhileDisconnected(message("too-late")));
    }

    @Test
    public void numberOfStanzasAcceptedWhileDisconnectedIsLimited() throws Exception {
        enableStreamManagement(true);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        final int maxUnacknowledgedStanzas = 1024;
        Message message = message("message");
        for (int i = 0; i < maxUnacknowledgedStanzas; i++) {
            assertTrue(connectionInternal.outgoingElementHook.offerWhileDisconnected(message));
        }
        assertFalse(connectionInternal.outgoingElementHook.offerWhileDisconnected(message));
    }

    /**
     * Enable stream management and hand as many stanzas to the transport as it takes to put the outgoing queue on
     * hold.
     */
    private void handOverMaxUnacknowledgedStanzas() throws IOException {
        final int maxUnacknowledgedStanzas = 1024;

        enableStreamManagement(true);
        // No predicate requests an acknowledgement.
        module.removeAllRequestAckPredicates();

        for (int i = 1; i < maxUnacknowledgedStanzas; i++) {
            connectionInternal.handOver(message("message-" + i));
        }
        // An acknowledgement was requested when the high water mark was reached.
        assertSame(AckRequest.INSTANCE, connectionInternal.pollPriorityElement());
        assertFalse(connectionInternal.outgoingElementHook.isOutgoingQueueOnHold());
        assertEquals(0, connectionInternal.scheduledCount);

        connectionInternal.handOver(message("message-" + maxUnacknowledgedStanzas));
    }

    @Test
    public void outgoingQueueIsOnHoldUntilStanzasAreAcknowledged() throws Exception {
        handOverMaxUnacknowledgedStanzas();

        // An acknowledgement is requested, as no further stanzas are sent until the server acknowledged some.
        assertSame(AckRequest.INSTANCE, connectionInternal.pollPriorityElement());

        assertTrue(connectionInternal.outgoingElementHook.isOutgoingQueueOnHold());
        // The timeout is scheduled once an element is withheld.
        assertEquals(1, connectionInternal.scheduledCount);
        assertEquals(60_000 + REPLY_TIMEOUT_MILLIS, connectionInternal.scheduledDelayMillis);
        assertTrue(connectionInternal.outgoingElementHook.isOutgoingQueueOnHold());
        assertEquals(1, connectionInternal.scheduledCount);

        final int notifyCountBefore = connectionInternal.notifyAboutNewOutgoingElementsCount;
        connectionInternal.receive(new AckAnswer(1));
        assertFalse(connectionInternal.outgoingElementHook.isOutgoingQueueOnHold());
        // The transport was notified that it can retrieve elements again, and the timeout got cancelled.
        assertEquals(notifyCountBefore + 1, connectionInternal.notifyAboutNewOutgoingElementsCount);
        verify(connectionInternal.scheduledAction).cancel();

        // The timeout does nothing if it runs nevertheless.
        connectionInternal.scheduledRunnable.run();
        assertNull(connectionInternal.connectionError);
    }

    @Test
    public void connectionErrorIfStanzasAreNotAcknowledgedInTime() throws Exception {
        handOverMaxUnacknowledgedStanzas();
        assertTrue(connectionInternal.outgoingElementHook.isOutgoingQueueOnHold());

        connectionInternal.scheduledRunnable.run();
        assertInstanceOf(IOException.class, connectionInternal.connectionError);
        // The stream is still resumable.
        assertTrue(module.isDisconnectedButSmResumptionPossible());
    }

    @Test
    public void outgoingQueueIsNotOnHoldIfStreamManagementIsNotEnabledOnStream() throws Exception {
        handOverMaxUnacknowledgedStanzas();
        assertTrue(connectionInternal.outgoingElementHook.isOutgoingQueueOnHold());

        // After the connection got disconnected, the queue must not be on hold. Otherwise the elements which are
        // required to establish the next stream could not be sent.
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());
        assertFalse(connectionInternal.outgoingElementHook.isOutgoingQueueOnHold());
        verify(connectionInternal.scheduledAction).cancel();
    }

    @Test
    public void settings() {
        assertTrue(module.isStreamManagementEnabled());
        assertTrue(module.isStreamResumptionEnabled());
        assertEquals(Integer.MAX_VALUE, module.getMaxSmResumptionTime());

        module.setStreamManagementEnabled(false);
        assertFalse(module.isStreamManagementEnabled());
        // Enabling stream resumption also enables stream management.
        module.setStreamResumptionEnabled(true);
        assertTrue(module.isStreamManagementEnabled());

        module.setPreferredResumptionTime(60);
        assertEquals(60, module.getMaxSmResumptionTime());
    }

    /**
     * An internal connection interface which records what the stream management module registers and invokes.
     */
    private static final class TestConnectionInternal extends ModularXmppClientToServerConnectionInternal {

        private IncomingStanzaHook incomingStanzaHook;
        private OutgoingElementHook outgoingElementHook;
        private ConnectionShutdownHook connectionShutdownHook;
        private final Map<Class<? extends Nonza>, NonzaListener<? extends Nonza>> nonzaListeners = new HashMap<>();

        private Exception connectionError;
        private int notifyWaitingThreadsCount;
        private int notifyAboutNewOutgoingElementsCount;
        private int scheduledCount;
        private Runnable scheduledRunnable;
        private long scheduledDelayMillis;
        private final ScheduledAction scheduledAction = mock(ScheduledAction.class);

        private TestConnectionInternal() {
            super(mockConnection(), null, null);
        }

        private static ModularXmppClientToServerConnection mockConnection() {
            ModularXmppClientToServerConnection connection = mock(ModularXmppClientToServerConnection.class);
            when(connection.getReplyTimeout()).thenReturn(REPLY_TIMEOUT_MILLIS);
            return connection;
        }

        @SuppressWarnings("unchecked")
        private <N extends Nonza> void receive(N nonza) throws IOException {
            NonzaListener<N> nonzaListener = (NonzaListener<N>) nonzaListeners.get(nonza.getClass());
            nonzaListener.accept(nonza);
        }

        private void handOver(TopLevelStreamElement element) {
            outgoingElementHook.onElementHandedToTransport(element);
        }

        private boolean hasPriorityElement() {
            return outgoingElementHook.hasPriorityElement();
        }

        private TopLevelStreamElement pollPriorityElement() {
            boolean hasPriorityElement = outgoingElementHook.hasPriorityElement();
            TopLevelStreamElement element = outgoingElementHook.pollPriorityElement();
            assertEquals(hasPriorityElement, element != null);
            return element;
        }

        /**
         * Retrieve the next priority element and hand it to the transport, like the connection does.
         *
         * @return the next priority element or <code>null</code>.
         */
        private TopLevelStreamElement pollAndHandOverPriorityElement() {
            TopLevelStreamElement element = pollPriorityElement();
            if (element != null) {
                handOver(element);
            }
            return element;
        }

        @Override
        public void addIncomingStanzaHook(IncomingStanzaHook incomingStanzaHook) {
            this.incomingStanzaHook = incomingStanzaHook;
        }

        @Override
        public void addOutgoingElementHook(OutgoingElementHook outgoingElementHook) {
            this.outgoingElementHook = outgoingElementHook;
        }

        @Override
        public void addConnectionShutdownHook(ConnectionShutdownHook connectionShutdownHook) {
            this.connectionShutdownHook = connectionShutdownHook;
        }

        @Override
        public <N extends Nonza> void addNonzaListener(Class<N> nonzaClass, NonzaListener<N> nonzaListener) {
            nonzaListeners.put(nonzaClass, nonzaListener);
        }

        @Override
        public void notifyConnectionError(Exception e) {
            connectionError = e;
            // Like the connection, shut down instantly if there is a connection error.
            connectionShutdownHook.afterDisconnect(true, e, Collections.emptyList());
        }

        @Override
        public void notifyWaitingThreads() {
            notifyWaitingThreadsCount++;
        }

        @Override
        public void notifyAboutNewOutgoingElements() {
            notifyAboutNewOutgoingElementsCount++;
        }

        @Override
        public void asyncGo(Runnable runnable) {
            // Run synchronously to keep the tests deterministic.
            runnable.run();
        }

        @Override
        public ScheduledAction schedule(Runnable runnable, long delay, TimeUnit unit) {
            scheduledCount++;
            scheduledRunnable = runnable;
            scheduledDelayMillis = unit.toMillis(delay);
            return scheduledAction;
        }

        @Override
        public boolean isResourceBound() {
            return true;
        }

        @Override
        public boolean hasPendingOutgoingElements() {
            return outgoingElementHook.hasPriorityElement();
        }

        @Override
        public TopLevelStreamElement pollNextOutgoingElement() {
            return pollAndHandOverPriorityElement();
        }

        @Override
        public XmlEnvironment getOutgoingStreamXmlEnvironment() {
            return null;
        }

        @Override
        public void parseAndProcessElement(String wrappedCompleteIncomingElement) {
        }

        @Override
        public String onStreamOpen(XmlPullParser parser) {
            return null;
        }

        @Override
        public void onStreamClosed() {
        }

        @Override
        public void fireFirstLevelElementSendListeners(TopLevelStreamElement element) {
        }

        @Override
        public void invokeConnectionStateMachineListener(ConnectionStateEvent connectionStateEvent) {
        }

        @Override
        public void addXmppInputOutputFilter(XmppInputOutputFilter xmppInputOutputFilter) {
        }

        @Override
        public ListIterator<XmppInputOutputFilter> getXmppInputOutputFilterBeginIterator() {
            return Collections.emptyListIterator();
        }

        @Override
        public ListIterator<XmppInputOutputFilter> getXmppInputOutputFilterEndIterator() {
            return Collections.emptyListIterator();
        }

        @Override
        public void prepareToWaitForFeaturesReceived() {
        }

        @Override
        public void waitForFeaturesReceived(String waitFor) {
        }

        @Override
        public void newStreamOpenWaitForFeaturesSequence(String waitFor) {
        }

        @Override
        public SmackTlsContext getSmackTlsContext() {
            return null;
        }

        @Override
        public SSLSession getSslSession() {
            return null;
        }

        @Override
        public <SN extends Nonza, FN extends Nonza> SN sendAndWaitForResponse(Nonza nonza, Class<SN> successNonzaClass,
                        Class<FN> failedNonzaClass) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <SN extends Nonza, FN extends Nonza> SN sendAndWaitForResponse(Nonza nonza,
                        Collection<Class<? extends SN>> successNonzaClasses, Class<FN> failedNonzaClass) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setBoundUser(EntityFullJid boundUser) {
        }

        @Override
        public void waitForConditionOrThrowConnectionException(Supplier<Boolean> condition, String waitFor) {
        }

        @Override
        public void setCompressionEnabled(boolean compressionEnabled) {
        }

        @Override
        public void setTransport(XmppClientToServerTransport xmppTransport) {
        }

        @Override
        public void notifyDataReceived() {
        }
    }
}
