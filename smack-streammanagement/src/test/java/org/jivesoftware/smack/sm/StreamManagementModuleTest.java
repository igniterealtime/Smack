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
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.StanzaListener;
import org.jivesoftware.smack.XMPPException.StreamErrorException;
import org.jivesoftware.smack.XmppInputOutputFilter;
import org.jivesoftware.smack.bind2.element.Bind2Elements;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection.AuthenticatedAndResourceBoundStateDescriptor;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection.ConnectedButUnauthenticatedStateDescriptor;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.c2s.XmppClientToServerTransport;
import org.jivesoftware.smack.c2s.internal.ConnectionShutdownHook;
import org.jivesoftware.smack.c2s.internal.IncomingStanzaHook;
import org.jivesoftware.smack.c2s.internal.ModularXmppClientToServerConnectionInternal;
import org.jivesoftware.smack.c2s.internal.OutgoingElementHook;
import org.jivesoftware.smack.c2s.internal.WalkStateGraphContext;
import org.jivesoftware.smack.fsm.ConnectionStateEvent;
import org.jivesoftware.smack.internal.SmackTlsContext;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.Nonza;
import org.jivesoftware.smack.packet.Presence;
import org.jivesoftware.smack.packet.Stanza;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.packet.StreamClose;
import org.jivesoftware.smack.packet.StreamError;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.packet.XmlElement;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.sasl.SASLMechanism;
import org.jivesoftware.smack.sasl.packet.Sasl2Feature;
import org.jivesoftware.smack.sasl.packet.Sasl2Nonza;
import org.jivesoftware.smack.sasl.sasl2.Sasl2Authentication.Sasl2AuthenticationResult;
import org.jivesoftware.smack.sasl.sasl2.Sasl2AuthenticationHook;
import org.jivesoftware.smack.sm.StreamManagementException.StreamIdDoesNotMatchException;
import org.jivesoftware.smack.sm.StreamManagementException.StreamManagementCounterError;
import org.jivesoftware.smack.sm.StreamManagementException.StreamManagementNotEnabledException;
import org.jivesoftware.smack.sm.packet.StreamManagement;
import org.jivesoftware.smack.sm.packet.StreamManagement.AckAnswer;
import org.jivesoftware.smack.sm.packet.StreamManagement.AckRequest;
import org.jivesoftware.smack.sm.packet.StreamManagement.Enable;
import org.jivesoftware.smack.sm.packet.StreamManagement.Enabled;
import org.jivesoftware.smack.sm.packet.StreamManagement.Failed;
import org.jivesoftware.smack.sm.packet.StreamManagement.Resume;
import org.jivesoftware.smack.sm.packet.StreamManagement.Resumed;
import org.jivesoftware.smack.sm.packet.StreamManagement.StreamManagementFeature;
import org.jivesoftware.smack.sm.predicates.ForEveryStanza;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.xml.XmlPullParser;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jxmpp.jid.EntityFullJid;
import org.jxmpp.jid.JidTestUtil;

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
    public void predicatesAreNotInvokedWhileStateOfModuleIsLocked() throws Exception {
        enableStreamManagement(true);
        module.removeAllRequestAckPredicates();
        final boolean[] stateOfModuleWasAccessible = new boolean[1];
        module.addRequestAckPredicate(stanza -> {
            // The predicates are code of the user. Another thread must be able to use the module while a predicate
            // is invoked, as otherwise a predicate which waits for a lock held by such a thread causes a deadlock.
            Thread thread = new Thread(() -> module.isSmResumptionPossible());
            thread.start();
            try {
                thread.join(5000);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            stateOfModuleWasAccessible[0] = !thread.isAlive();
            return true;
        });

        connectionInternal.handOver(message("first"));
        assertTrue(stateOfModuleWasAccessible[0]);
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

    /**
     * The removal which is scheduled when a stanza ID acknowledged listener is added only removes this registration. A
     * listener which replaced it is removed by its own removal.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void expiryOfReplacedStanzaIdAcknowledgedListenerDoesNotRemoveReplacement() throws Exception {
        enableStreamManagement(true);
        List<Stanza> acknowledgedByReplaced = new ArrayList<>();
        List<Stanza> acknowledgedByReplacement = new ArrayList<>();
        StanzaListener replaced = acknowledgedByReplaced::add;
        StanzaListener replacement = acknowledgedByReplacement::add;

        assertNull(module.addStanzaIdAcknowledgedListener("first", replaced));
        Runnable expiryOfReplaced = connectionInternal.scheduledRunnable;
        assertSame(replaced, module.addStanzaIdAcknowledgedListener("first", replacement));

        // The replacement has an expiry of its own. The one of the replaced listener must not remove it.
        expiryOfReplaced.run();
        Message first = message("first");
        handOver(first);
        connectionInternal.receive(new AckAnswer(1));
        assertEquals(Collections.singletonList(first), acknowledgedByReplacement);

        // But the expiry of the replacement removes it.
        module.addStanzaIdAcknowledgedListener("second", replaced);
        module.addStanzaIdAcknowledgedListener("second", replacement);
        connectionInternal.scheduledRunnable.run();
        handOver(message("second"));
        connectionInternal.receive(new AckAnswer(2));
        assertEquals(Collections.singletonList(first), acknowledgedByReplacement);
        assertEquals(Collections.emptyList(), acknowledgedByReplaced);
    }

    /**
     * If the same stanza ID acknowledged listener is added again for a stanza ID, for example because the stanza is
     * sent again, then the expiry of the first registration does not remove the later one.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void expiryOfStanzaIdAcknowledgedListenerDoesNotRemoveLaterRegistrationOfSameListener() throws Exception {
        enableStreamManagement(true);
        StanzaListener listener = stanza -> { };

        assertNull(module.addStanzaIdAcknowledgedListener("first", listener));
        Runnable expiryOfFirstRegistration = connectionInternal.scheduledRunnable;
        assertSame(listener, module.addStanzaIdAcknowledgedListener("first", listener));

        expiryOfFirstRegistration.run();
        assertSame(listener, module.removeStanzaIdAcknowledgedListener("first"));
    }

    @Test
    public void nullStanzaIdAcknowledgedListenerIsRejected() throws Exception {
        enableStreamManagement(true);
        assertThrows(IllegalArgumentException.class, () -> module.addStanzaIdAcknowledgedListener("first", null));
        // Nothing was registered, hence no removal was scheduled either.
        assertEquals(0, connectionInternal.scheduledCount);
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
    public void lowerHandledCountIsConnectionError() throws Exception {
        enableStreamManagement(true);
        handOver(message("first"), message("second"));
        connectionInternal.receive(new AckAnswer(2));
        assertNull(connectionInternal.connectionError);

        // The server reports a lower number of handled stanzas than it did before.
        connectionInternal.receive(new AckAnswer(1));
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

    /**
     * A stanza which is sent after the resumption of the stream was requested, but before the result of the request
     * was processed, is counted by the server once it resumed the stream. Hence it has to be tracked, as otherwise the
     * number of handled stanzas reported by the server no longer matches the unacknowledged stanzas.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void stanzaSentWhileResumptionIsPendingIsTracked() throws Exception {
        List<Stanza> acknowledged = new ArrayList<>();
        module.addStanzaAcknowledgedListener(acknowledged::add);

        enableStreamManagement(true);
        Message notHandled = message("not-handled");
        handOver(notHandled);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        Resume resume = module.prepareResume();
        connectionInternal.handOver(resume);
        // Another thread sends a stanza before the result of the request to resume the stream was received.
        Message sentWhileResumptionPending = message("sent-while-resumption-pending");
        handOver(sentWhileResumptionPending);

        connectionInternal.receive(new Resumed(0, SM_ID));
        assertSame(notHandled, connectionInternal.pollAndHandOverPriorityElement());
        assertSame(AckRequest.INSTANCE, connectionInternal.pollAndHandOverPriorityElement());

        // The server received the stanza which was sent while the resumption was pending first.
        connectionInternal.receive(new AckAnswer(1));
        assertEquals(Collections.singletonList(sentWhileResumptionPending), acknowledged);
        connectionInternal.receive(new AckAnswer(2));
        assertEquals(Arrays.asList(sentWhileResumptionPending, notHandled), acknowledged);
        assertNull(connectionInternal.connectionError);
    }

    @Test
    public void stanzaSentWhileResumptionIsPendingIsSentAgainIfResumptionFails() throws Exception {
        enableStreamManagement(true);
        Message notHandled = message("not-handled");
        handOver(notHandled);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        connectionInternal.handOver(module.prepareResume());
        Message sentWhileResumptionPending = message("sent-while-resumption-pending");
        handOver(sentWhileResumptionPending);
        connectionInternal.receive(new Failed());

        // No resource was bound when the stanza was sent, so it is sent again via the new stream.
        module.prepareNewStream(false);
        module.handleStanzasOfPreviousSession();
        assertSame(notHandled, connectionInternal.pollAndHandOverPriorityElement());
        assertSame(sentWhileResumptionPending, connectionInternal.pollAndHandOverPriorityElement());
        assertNull(connectionInternal.pollPriorityElement());
    }

    /**
     * If the server does not respond to the request to resume the stream, then the login fails, and the state which
     * requested the resumption is reset before the connection is shut down. The request is no longer pending, hence
     * the stanzas which are handed to the transport from then on must not be considered as counted by the server once
     * a later request succeeds.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void stanzaSentAfterUnansweredResumptionRequestIsNotTracked() throws Exception {
        List<Stanza> acknowledged = new ArrayList<>();
        module.addStanzaAcknowledgedListener(acknowledged::add);

        enableStreamManagement(true);
        Message notHandled = message("not-handled");
        handOver(notHandled);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        connectionInternal.handOver(module.prepareResume());
        Message sentWhileResumptionPending = message("sent-while-resumption-pending");
        handOver(sentWhileResumptionPending);
        // The server does not respond, so the state which requested the resumption is reset.
        module.resetResumeRequest();
        Message sentAfterwards = message("sent-afterwards");
        handOver(sentAfterwards);

        // The next request to resume the stream succeeds.
        connectionInternal.handOver(module.prepareResume());
        connectionInternal.receive(new Resumed(0, SM_ID));
        // We do not know if the server received the stanza which was sent while the first request was pending,
        // hence it is sent again.
        assertSame(notHandled, connectionInternal.pollAndHandOverPriorityElement());
        assertSame(sentWhileResumptionPending, connectionInternal.pollAndHandOverPriorityElement());
        assertSame(AckRequest.INSTANCE, connectionInternal.pollAndHandOverPriorityElement());

        // The stanza which was sent after the first request was given up is not tracked.
        connectionInternal.receive(new AckAnswer(2));
        assertEquals(Arrays.asList(notHandled, sentWhileResumptionPending), acknowledged);
        assertNull(connectionInternal.connectionError);
    }

    @Test
    public void resumptionRequestWhichWasGivenUpBeforeItWasSentIsNotPending() throws Exception {
        enableStreamManagement(true);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        Resume resume = module.prepareResume();
        // The request is given up while it is still in the outgoing queue of the connection.
        module.resetResumeRequest();
        connectionInternal.handOver(resume);
        handOver(message("sent-afterwards"));

        connectionInternal.handOver(module.prepareResume());
        connectionInternal.receive(new Resumed(0, SM_ID));
        assertNull(connectionInternal.pollPriorityElement());

        // The stanza is not tracked, hence there is no stanza the server could acknowledge.
        connectionInternal.receive(new AckAnswer(1));
        assertInstanceOf(StreamManagementCounterError.class, connectionInternal.connectionError);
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
    public void unacknowledgedStanzasAreRetainedIfFailedResumptionReportsInvalidHandledCount() throws Exception {
        enableStreamManagement(true);
        Message first = message("first");
        Message second = message("second");
        handOver(first, second);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        // The resumption fails, and the server reports that it handled more stanzas than we sent.
        module.prepareResume();
        connectionInternal.receive(new Failed(null, null, 5L));
        // This is not fatal, as the stream management session is gone anyway.
        assertNull(connectionInternal.connectionError);

        // But the unacknowledged stanzas must still be sent again.
        module.prepareNewStream(false);
        module.handleStanzasOfPreviousSession();
        assertSame(first, connectionInternal.pollAndHandOverPriorityElement());
        assertSame(second, connectionInternal.pollAndHandOverPriorityElement());
        assertNull(connectionInternal.pollPriorityElement());
    }

    @Test
    public void stanzasToSendAgainDoNotStayPriorityElementsAfterOrderlyShutdown() throws Exception {
        enableStreamManagement(true);
        Message notHandled = message("not-handled");
        handOver(notHandled);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        // The resumption fails and a new stream without stream management is established.
        module.prepareResume();
        connectionInternal.receive(new Failed());
        module.prepareNewStream(false);
        module.handleStanzasOfPreviousSession();
        assertTrue(connectionInternal.hasPriorityElement());

        // The connection is disconnected orderly, but the stanza could not be sent before.
        connectionInternal.connectionShutdownHook.beforeStreamClose();
        connectionInternal.connectionShutdownHook.afterDisconnect(false, null, Collections.emptyList());
        // There must not be a priority element, as it would be sent ahead of the stream open of the next connection.
        assertFalse(connectionInternal.hasPriorityElement());

        // The stanza is sent again once the next stream was established.
        module.prepareNewStream(false);
        module.handleStanzasOfPreviousSession();
        assertSame(notHandled, connectionInternal.pollAndHandOverPriorityElement());
    }

    /**
     * If the orderly close of a stream with stream management does not complete, for example because the connection
     * is lost after the server closed its stream, then the stanzas which were left in the outgoing queue of the
     * connection never reached the server. They are sent again once the next stream was established, in the order in
     * which they would have been sent, unlike the unacknowledged stanzas, which are dropped as the session ended.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void unsentStanzasAreKeptIfOrderlyShutdownDoesNotComplete() throws Exception {
        enableStreamManagement(true);
        handOver(message("unacknowledged"));

        Presence leaveRoom = StanzaBuilder.buildPresence()
                        .ofType(Presence.Type.unavailable)
                        .to("room@muc.example.org/nick")
                        .build();
        Message unsent = message("unsent");
        Presence unavailable = StanzaBuilder.buildPresence().ofType(Presence.Type.unavailable).build();

        // The connection is lost before the elements in the outgoing queue, and hence the closing stream element,
        // were handed to the transport.
        connectionInternal.connectionShutdownHook.beforeStreamClose();
        connectionInternal.connectionShutdownHook.afterDisconnect(false, null,
                        Arrays.asList(leaveRoom, unsent, unavailable));
        assertFalse(module.isSmResumptionPossible());
        // There must not be a priority element, as it would be sent ahead of the stream open of the next connection.
        assertFalse(connectionInternal.hasPriorityElement());

        module.prepareNewStream(false);
        module.handleStanzasOfPreviousSession();
        assertSame(leaveRoom, connectionInternal.pollAndHandOverPriorityElement());
        assertSame(unsent, connectionInternal.pollAndHandOverPriorityElement());
        assertSame(unavailable, connectionInternal.pollAndHandOverPriorityElement());
        assertNull(connectionInternal.pollPriorityElement());
    }

    /**
     * Like {@link #unsentStanzasAreKeptIfOrderlyShutdownDoesNotComplete()}, but for the stanzas which the server
     * reported as not handled when it resumed the stream, and which were not sent again before the stream was closed.
     * They are sent ahead of the stanzas which were left in the outgoing queue, as they would have been.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void stanzasToSendAgainAreKeptIfOrderlyShutdownDoesNotComplete() throws Exception {
        enableStreamManagement(true);
        Message notHandled = message("not-handled");
        Presence leaveRoom = StanzaBuilder.buildPresence()
                        .ofType(Presence.Type.unavailable)
                        .to("room@muc.example.org/nick")
                        .build();
        handOver(notHandled, leaveRoom);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, new IOException("Connection reset"),
                        Collections.emptyList());

        // The stream is resumed, but the server did not handle the stanzas, so they have to be sent again.
        module.prepareResume();
        connectionInternal.receive(new Resumed(0, SM_ID));
        assertTrue(connectionInternal.hasPriorityElement());

        // The stream is closed orderly, but the connection is lost before the stanzas were sent again.
        Message unsent = message("unsent");
        connectionInternal.connectionShutdownHook.beforeStreamClose();
        connectionInternal.connectionShutdownHook.afterDisconnect(false, null, Collections.singletonList(unsent));
        assertFalse(module.isSmResumptionPossible());
        assertFalse(connectionInternal.hasPriorityElement());

        module.prepareNewStream(false);
        module.handleStanzasOfPreviousSession();
        assertSame(notHandled, connectionInternal.pollAndHandOverPriorityElement());
        assertSame(leaveRoom, connectionInternal.pollAndHandOverPriorityElement());
        assertSame(unsent, connectionInternal.pollAndHandOverPriorityElement());
        assertNull(connectionInternal.pollPriorityElement());
    }

    /**
     * The presences which were not sent are sent again like the other stanzas, in the order in which they would have
     * been sent, unavailable presences included. They are sent again during the login, before the initial presence of
     * the new session. Hence the presence which was sent last determines the presence of the user towards an entity
     * until then, for example towards a resource of a contact which was meant to receive directed presence, or in a
     * multi-user chat room, no matter under which nickname the room was left.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void presencesWhichWereNotSentAreSentAgainInOrder() throws Exception {
        enableStreamManagement(true);
        Presence availableToPhone = StanzaBuilder.buildPresence().to("juliet@example.org/phone").build();
        Presence unavailableToLaptop = StanzaBuilder.buildPresence()
                        .ofType(Presence.Type.unavailable)
                        .to("juliet@example.org/laptop")
                        .build();
        Presence changeNickname = StanzaBuilder.buildPresence().to("room@muc.example.org/new-nick").build();
        Presence leaveRoom = StanzaBuilder.buildPresence()
                        .ofType(Presence.Type.unavailable)
                        .to("room@muc.example.org/nick")
                        .build();
        Presence unavailable = StanzaBuilder.buildPresence().ofType(Presence.Type.unavailable).build();
        List<TopLevelStreamElement> unsent = Arrays.asList(availableToPhone, unavailableToLaptop, changeNickname,
                        leaveRoom, unavailable);

        connectionInternal.connectionShutdownHook.beforeStreamClose();
        connectionInternal.connectionShutdownHook.afterDisconnect(false, null, unsent);

        module.prepareNewStream(false);
        module.handleStanzasOfPreviousSession();
        for (TopLevelStreamElement element : unsent) {
            assertSame(element, connectionInternal.pollAndHandOverPriorityElement());
        }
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

    /**
     * If the last stanza dropped listener is removed while the listeners are informed about dropped stanzas, here by
     * the listener itself, then it is still informed about the remaining stanzas. Otherwise those would neither be
     * handed to a listener nor be sent again.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void stanzaDroppedListenerWhichRemovesItselfIsInformedAboutAllDroppedStanzas() throws Exception {
        List<Stanza> dropped = new ArrayList<>();
        StanzaListener listener = new StanzaListener() {
            @Override
            public void processStanza(Stanza stanza) {
                dropped.add(stanza);
                module.removeStanzaDroppedListener(this);
            }
        };
        module.addStanzaDroppedListener(listener);

        enableStreamManagement(false);
        Message first = message("first");
        Message second = message("second");
        handOver(first, second);
        // The stream is not resumable.
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        module.prepareNewStream(true);
        module.handleStanzasOfPreviousSession();
        assertEquals(Arrays.asList(first, second), dropped);
        assertFalse(connectionInternal.hasPriorityElement());
        // The listener was removed.
        assertFalse(module.removeStanzaDroppedListener(listener));
    }

    @Test
    public void throwingStanzaDroppedListenerDoesNotAffectOtherListenersAndStanzas() throws Exception {
        List<Stanza> dropped = new ArrayList<>();
        module.addStanzaDroppedListener(stanza -> {
            throw new IllegalStateException("Thrown by test stanza dropped listener");
        });
        module.addStanzaDroppedListener(dropped::add);

        enableStreamManagement(false);
        Message first = message("first");
        Message second = message("second");
        handOver(first, second);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        module.prepareNewStream(true);
        // The exception of the listener must not propagate, as this would abort the login.
        module.handleStanzasOfPreviousSession();
        assertEquals(Arrays.asList(first, second), dropped);
    }

    /**
     * Nothing prevents the user of a connection from logging in as a different user. The stanzas of a previous
     * stream management session must not be sent again in this case, as they would be sent in the name of the wrong
     * user.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void stanzasOfPreviousSessionAreNotSentAgainForDifferentUser() throws Exception {
        enableStreamManagement(true);
        handOver(message("not-handled"));
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        // Another user logs in. The stream of the previous user can not be resumed.
        connectionInternal.handOver(module.prepareResume());
        connectionInternal.receive(new Failed());
        when(connectionInternal.connection.getUser()).thenReturn(JidTestUtil.FULL_JID_2_RESOURCE_1);

        module.prepareNewStream(false);
        module.handleStanzasOfPreviousSession();
        assertFalse(connectionInternal.hasPriorityElement());

        // The stanzas were discarded, they are not sent if the previous user logs in again later on.
        when(connectionInternal.connection.getUser()).thenReturn(JID);
        module.prepareNewStream(false);
        module.handleStanzasOfPreviousSession();
        assertFalse(connectionInternal.hasPriorityElement());
    }

    @Test
    public void stanzasOfPreviousSessionAreNotHandedToStanzaDroppedListenersForDifferentUser() throws Exception {
        List<Stanza> dropped = new ArrayList<>();
        module.addStanzaDroppedListener(dropped::add);

        enableStreamManagement(false);
        handOver(message("not-handled"));
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        // Another user logs in and stream management gets enabled for the new stream.
        when(connectionInternal.connection.getUser()).thenReturn(JidTestUtil.FULL_JID_2_RESOURCE_1);
        enableStreamManagement(false);
        module.handleStanzasOfPreviousSession();
        // The listeners typically send the stanzas again, hence they are not informed.
        assertTrue(dropped.isEmpty());
        assertFalse(connectionInternal.hasPriorityElement());
    }

    @Test
    public void stanzasOfPreviousSessionAreSentAgainForSameUserWithDifferentResource() throws Exception {
        enableStreamManagement(false);
        Message notHandled = message("not-handled");
        handOver(notHandled);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        when(connectionInternal.connection.getUser()).thenReturn(JidTestUtil.FULL_JID_1_RESOURCE_2);
        module.prepareNewStream(false);
        module.handleStanzasOfPreviousSession();
        assertSame(notHandled, connectionInternal.pollAndHandOverPriorityElement());
    }

    /**
     * The stanzas of one user may outlive the session of another user, namely if the login of the other user fails
     * after stream management got enabled, but before the stanzas of the previous session were taken care of. They
     * must still not be sent in the name of the other user later on.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void stanzasOfPreviousSessionOutliveSessionOfDifferentUser() throws Exception {
        enableStreamManagement(false);
        handOver(message("not-handled-of-first-user"));
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        // Another user logs in. Stream management gets enabled, but the connection is lost before the stanzas of the
        // previous session were taken care of.
        when(connectionInternal.connection.getUser()).thenReturn(JidTestUtil.FULL_JID_2_RESOURCE_1);
        enableStreamManagement(true);
        Message notHandledOfSecondUser = message("not-handled-of-second-user");
        handOver(notHandledOfSecondUser);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        // The stream of the second user can not be resumed, so a new stream is established.
        connectionInternal.handOver(module.prepareResume());
        connectionInternal.receive(new Failed());
        module.prepareNewStream(false);
        module.handleStanzasOfPreviousSession();
        assertSame(notHandledOfSecondUser, connectionInternal.pollAndHandOverPriorityElement());
        assertNull(connectionInternal.pollPriorityElement());
    }

    @Test
    public void stanzasOfPreviousSessionAreNotSentAgainForDifferentUserInline() throws Exception {
        enableStreamManagementInline(SM_ID);
        handOver(message("not-handled"));
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        Sasl2AuthenticationHook hook = module.newInlineStreamManagementHook(newWalkStateGraphContext());
        List<XmlElement> extensions = newAuthenticateExtensions();
        hook.addAuthenticateExtensions(sasl2FeatureWithInlineStreamManagement(), null, extensions);
        connectionInternal.receive(new Sasl2Nonza.Success(null, JidTestUtil.FULL_JID_2_RESOURCE_1, null));

        // The server could not resume the stream. It bound a resource of a different user, for which it enabled
        // stream management.
        Bind2Elements.Bound bound = new Bind2Elements.Bound(null,
                        Collections.singletonList(new Enabled("another-sm-id", true)));
        hook.onSasl2Success(sasl2Result(JidTestUtil.FULL_JID_2_RESOURCE_1, new Failed(), bound), extensions);

        assertTrue(module.isSmEnabled());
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

    /**
     * A stream error ends the stream management session, but the stanzas which were left in the outgoing queue of the
     * connection never reached the server. They are sent again once the next stream was established, like after an
     * incomplete orderly shutdown.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void unsentStanzasAreKeptIfStreamErrorEndsSession() throws Exception {
        enableStreamManagement(true);
        handOver(message("unacknowledged"));
        Message unsent = message("unsent");
        Presence unavailable = StanzaBuilder.buildPresence().ofType(Presence.Type.unavailable).build();

        StreamError streamError = new StreamError(StreamError.Condition.system_shutdown, null, null, null);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, new StreamErrorException(streamError),
                        Arrays.asList(unsent, unavailable));
        assertFalse(module.isSmResumptionPossible());

        module.prepareNewStream(false);
        module.handleStanzasOfPreviousSession();
        assertSame(unsent, connectionInternal.pollAndHandOverPriorityElement());
        assertSame(unavailable, connectionInternal.pollAndHandOverPriorityElement());
        assertNull(connectionInternal.pollPriorityElement());
    }

    /**
     * If the server reports an invalid handled count, then the stream management session ends, as its state is no
     * longer in sync with the one of the server. This does not affect the stanzas which were not sent at all.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void unsentStanzasAreKeptIfCounterErrorEndsSession() throws Exception {
        enableStreamManagement(true);
        Message unacknowledged = message("unacknowledged");
        handOver(unacknowledged);
        Message unsent = message("unsent");

        // The server acknowledges two stanzas, but only one was sent, see tooHighHandledCountIsConnectionError(). The
        // connection then shuts down instantly and passes the elements left in its outgoing queue. The hook is invoked
        // directly, as the test connection does not pass any.
        StreamManagementCounterError counterError = new StreamManagementCounterError(2, 0, 2,
                        Collections.singletonList(unacknowledged));
        connectionInternal.connectionShutdownHook.afterDisconnect(true, counterError,
                        Collections.singletonList(unsent));
        assertFalse(module.isSmResumptionPossible());

        module.prepareNewStream(false);
        module.handleStanzasOfPreviousSession();
        assertSame(unsent, connectionInternal.pollAndHandOverPriorityElement());
        assertNull(connectionInternal.pollPriorityElement());
    }

    /**
     * A stream error only ends the stream management session if stream management was enabled for the stream which
     * the server terminated. If the server terminates the stream of a connection which is about to log in again, then
     * the session, which belongs to a previous stream, is still resumable.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void streamErrorOfStreamWithoutStreamManagementKeepsSession() throws Exception {
        enableStreamManagement(true);
        Message notHandled = message("not-handled");
        handOver(notHandled);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, new IOException("Connection reset"),
                        Collections.emptyList());
        assertTrue(module.isDisconnectedButSmResumptionPossible());

        // The connection is connected again, but the server terminates the stream before the resumption of the
        // session was requested.
        StreamError streamError = new StreamError(StreamError.Condition.system_shutdown, null, null, null);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, new StreamErrorException(streamError),
                        Collections.emptyList());
        assertTrue(module.isDisconnectedButSmResumptionPossible());

        connectionInternal.handOver(module.prepareResume());
        connectionInternal.receive(new Resumed(0, SM_ID));
        assertSame(notHandled, connectionInternal.pollAndHandOverPriorityElement());
    }

    /**
     * If the server terminates the stream after the resumption of the session was requested, then the session is not
     * resumed again, as the server potentially terminated the stream because of the request. But its stanzas are
     * kept.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void streamErrorAfterResumptionWasRequestedEndsSessionButKeepsStanzas() throws Exception {
        enableStreamManagement(true);
        Message notHandled = message("not-handled");
        handOver(notHandled);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, new IOException("Connection reset"),
                        Collections.emptyList());
        Message sentWhileDisconnected = message("sent-while-disconnected");
        assertTrue(connectionInternal.outgoingElementHook.offerWhileDisconnected(sentWhileDisconnected));

        connectionInternal.handOver(module.prepareResume());
        StreamError streamError = new StreamError(StreamError.Condition.internal_server_error, null, null, null);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, new StreamErrorException(streamError),
                        Collections.emptyList());
        assertFalse(module.isSmResumptionPossible());
        assertFalse(module.isDisconnectedButSmResumptionPossible());
        assertFalse(connectionInternal.outgoingElementHook.acceptsElementsWhileDisconnected());

        // The stanzas are sent again via the next stream.
        module.prepareNewStream(false);
        module.handleStanzasOfPreviousSession();
        assertSame(notHandled, connectionInternal.pollAndHandOverPriorityElement());
        assertSame(sentWhileDisconnected, connectionInternal.pollAndHandOverPriorityElement());
        assertNull(connectionInternal.pollPriorityElement());
    }

    /**
     * The server can only have terminated the stream because of the request to resume the session if it potentially
     * received the request. Hence the session is still resumable if the server terminates the stream before the
     * request was handed to the transport.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void streamErrorBeforeResumptionRequestWasHandedOverKeepsSession() throws Exception {
        enableStreamManagement(true);
        Message notHandled = message("not-handled");
        handOver(notHandled);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, new IOException("Connection reset"),
                        Collections.emptyList());

        // The resumption is requested, but the server terminates the stream while the request is still in the
        // outgoing queue of the connection.
        Resume resume = module.prepareResume();
        module.resetResumeRequest();
        StreamError streamError = new StreamError(StreamError.Condition.system_shutdown, null, null, null);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, new StreamErrorException(streamError),
                        Collections.singletonList(resume));
        assertTrue(module.isDisconnectedButSmResumptionPossible());
        assertTrue(connectionInternal.outgoingElementHook.acceptsElementsWhileDisconnected());

        connectionInternal.handOver(module.prepareResume());
        connectionInternal.receive(new Resumed(0, SM_ID));
        assertSame(notHandled, connectionInternal.pollAndHandOverPriorityElement());
    }

    /**
     * Like {@link #streamErrorBeforeResumptionRequestWasHandedOverKeepsSession()}, but the resumption is requested
     * inline with SASL2.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void streamErrorBeforeInlineResumptionRequestWasHandedOverKeepsSession() throws Exception {
        enableStreamManagement(true);
        handOver(message("not-handled"));
        connectionInternal.connectionShutdownHook.afterDisconnect(true, new IOException("Connection reset"),
                        Collections.emptyList());

        Sasl2AuthenticationHook hook = module.newInlineStreamManagementHook(newWalkStateGraphContext());
        List<XmlElement> extensions = newAuthenticateExtensions();
        hook.addAuthenticateExtensions(sasl2FeatureWithInlineStreamManagement(), null, extensions);
        assertTrue(getInlineResume(extensions) != null);
        // The server terminates the stream before the authenticate element was handed to the transport.
        module.resetInlineRequest();
        StreamError streamError = new StreamError(StreamError.Condition.system_shutdown, null, null, null);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, new StreamErrorException(streamError),
                        Collections.emptyList());
        assertTrue(module.isDisconnectedButSmResumptionPossible());
    }

    /**
     * A request to resume the session which was given up, but which was handed to the transport nevertheless, was
     * potentially received by the server. Hence a stream error ends the session in this case.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void streamErrorAfterGivenUpResumptionRequestWasHandedOverEndsSession() throws Exception {
        enableStreamManagement(true);
        Message notHandled = message("not-handled");
        handOver(notHandled);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, new IOException("Connection reset"),
                        Collections.emptyList());

        Resume resume = module.prepareResume();
        module.resetResumeRequest();
        connectionInternal.handOver(resume);
        StreamError streamError = new StreamError(StreamError.Condition.internal_server_error, null, null, null);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, new StreamErrorException(streamError),
                        Collections.emptyList());
        assertFalse(module.isSmResumptionPossible());
        assertFalse(module.isDisconnectedButSmResumptionPossible());
    }

    /**
     * Like {@link #streamErrorAfterGivenUpResumptionRequestWasHandedOverEndsSession()}, but the resumption is requested
     * inline with SASL2. The stanzas of the session are kept.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void streamErrorAfterGivenUpInlineResumptionRequestWasHandedOverEndsSession() throws Exception {
        enableStreamManagement(true);
        Message notHandled = message("not-handled");
        handOver(notHandled);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, new IOException("Connection reset"),
                        Collections.emptyList());

        Sasl2AuthenticationHook hook = module.newInlineStreamManagementHook(newWalkStateGraphContext());
        List<XmlElement> extensions = newAuthenticateExtensions();
        hook.addAuthenticateExtensions(sasl2FeatureWithInlineStreamManagement(), null, extensions);
        module.resetInlineRequest();
        connectionInternal.handOver(new Sasl2Nonza.Authenticate("ANONYMOUS", null, null, extensions));
        StreamError streamError = new StreamError(StreamError.Condition.internal_server_error, null, null, null);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, new StreamErrorException(streamError),
                        Collections.emptyList());
        assertFalse(module.isSmResumptionPossible());
        assertFalse(module.isDisconnectedButSmResumptionPossible());

        // The stanzas are sent again via the next stream.
        module.prepareNewStream(false);
        module.handleStanzasOfPreviousSession();
        assertSame(notHandled, connectionInternal.pollAndHandOverPriorityElement());
    }

    /**
     * An authenticate element of SASL2 which only requests to enable stream management, inline with the resource
     * binding, is not a request to resume the session. Hence a stream error which follows it does not end the session.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void streamErrorAfterInlineEnableRequestKeepsSession() throws Exception {
        enableStreamManagement(true);
        handOver(message("not-handled"));
        connectionInternal.connectionShutdownHook.afterDisconnect(true, new IOException("Connection reset"),
                        Collections.emptyList());

        // The server announces that stream management can be enabled inline, but not that a stream can be resumed
        // inline.
        Bind2Elements.Bind bindFeature = new Bind2Elements.Bind(Collections.singleton(StreamManagement.NAMESPACE));
        Sasl2Feature sasl2Feature = new Sasl2Feature(Collections.singletonList("ANONYMOUS"),
                        Collections.singletonList(bindFeature));
        Sasl2AuthenticationHook hook = module.newInlineStreamManagementHook(newWalkStateGraphContext());
        List<XmlElement> extensions = newAuthenticateExtensions();
        hook.addAuthenticateExtensions(sasl2Feature, null, extensions);
        assertNull(getInlineResume(extensions));
        assertTrue(getInlineEnable(extensions) != null);
        connectionInternal.handOver(new Sasl2Nonza.Authenticate("ANONYMOUS", null, null, extensions));

        StreamError streamError = new StreamError(StreamError.Condition.system_shutdown, null, null, null);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, new StreamErrorException(streamError),
                        Collections.emptyList());
        assertTrue(module.isDisconnectedButSmResumptionPossible());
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

    /**
     * If the user disconnects a connection which is disconnected but resumable, then the stream is no longer
     * resumed, and no further stanzas are accepted. But the stanzas which have not been acknowledged are not lost.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void disconnectOfDisconnectedConnectionEndsSessionButKeepsStanzas() throws Exception {
        enableStreamManagement(true);
        Message notHandled = message("not-handled");
        handOver(notHandled);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());
        Message sentWhileDisconnected = message("sent-while-disconnected");
        assertTrue(connectionInternal.outgoingElementHook.offerWhileDisconnected(sentWhileDisconnected));

        connectionInternal.connectionShutdownHook.disconnectRequestedWhileDisconnected();
        assertFalse(module.isSmResumptionPossible());
        assertFalse(module.isDisconnectedButSmResumptionPossible());
        assertFalse(connectionInternal.outgoingElementHook.acceptsElementsWhileDisconnected());
        assertFalse(connectionInternal.outgoingElementHook.offerWhileDisconnected(message("not-accepted")));
        assertFalse(connectionInternal.hasPriorityElement());

        // The stanzas are sent again via the next stream.
        module.prepareNewStream(false);
        module.handleStanzasOfPreviousSession();
        assertSame(notHandled, connectionInternal.pollAndHandOverPriorityElement());
        assertSame(sentWhileDisconnected, connectionInternal.pollAndHandOverPriorityElement());
        assertNull(connectionInternal.pollPriorityElement());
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

        final int asyncGoCount = connectionInternal.asyncGoCount;
        connectionInternal.scheduledRunnable.run();
        // The connection error is not reported by the thread which runs the scheduled action, as it must not block.
        assertEquals(asyncGoCount + 1, connectionInternal.asyncGoCount);
        assertInstanceOf(IOException.class, connectionInternal.connectionError);
        // The stream is still resumable.
        assertTrue(module.isDisconnectedButSmResumptionPossible());
    }

    /**
     * Once the stream is about to be closed, the connection sends the elements which were withheld. Hence the timeout
     * which limits the hold must not report a connection error for a connection which is disconnected orderly.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void timeoutIsCancelledWhenStreamIsAboutToBeClosed() throws Exception {
        handOverMaxUnacknowledgedStanzas();
        assertTrue(connectionInternal.outgoingElementHook.isOutgoingQueueOnHold());
        assertEquals(1, connectionInternal.scheduledCount);

        connectionInternal.connectionShutdownHook.beforeStreamClose();
        verify(connectionInternal.scheduledAction).cancel();

        // The timeout does nothing if it runs nevertheless.
        connectionInternal.scheduledRunnable.run();
        assertNull(connectionInternal.connectionError);

        // And it is not scheduled again if the connection asks about the hold once more.
        assertTrue(connectionInternal.outgoingElementHook.isOutgoingQueueOnHold());
        assertEquals(1, connectionInternal.scheduledCount);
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

    private static final EntityFullJid JID = JidTestUtil.FULL_JID_1_RESOURCE_1;

    private static Sasl2Feature sasl2FeatureWithInlineStreamManagement() {
        Bind2Elements.Bind bindFeature = new Bind2Elements.Bind(Collections.singleton(StreamManagement.NAMESPACE));
        return new Sasl2Feature(Collections.singletonList("ANONYMOUS"),
                        Arrays.asList(StreamManagementFeature.INSTANCE, bindFeature));
    }

    private static WalkStateGraphContext newWalkStateGraphContext() {
        return WalkStateGraphContext.builder(ConnectedButUnauthenticatedStateDescriptor.class,
                        AuthenticatedAndResourceBoundStateDescriptor.class).build();
    }

    /**
     * Create the extensions of a SASL2 authenticate element as they exist when the hook of the stream management
     * module is asked to add its extensions, that is, with the bind request of Bind 2.
     */
    private static List<XmlElement> newAuthenticateExtensions() {
        List<XmlElement> extensions = new ArrayList<>();
        extensions.add(new Bind2Elements.Bind("Smack"));
        return extensions;
    }

    private static Sasl2AuthenticationResult sasl2Result(EntityFullJid boundJid, XmlElement... successExtensions) {
        Sasl2Nonza.Success success = new Sasl2Nonza.Success(null, JID, Arrays.asList(successExtensions));
        return new Sasl2AuthenticationResult(null, success, JID, boundJid,
                        boundJid != null ? boundJid.getResourcepart() : null);
    }

    private static Enable getInlineEnable(List<XmlElement> authenticateExtensions) {
        for (XmlElement extension : authenticateExtensions) {
            if (!(extension instanceof Bind2Elements.Bind)) {
                continue;
            }
            Bind2Elements.Bind bind = (Bind2Elements.Bind) extension;
            assertEquals("Smack", bind.getTag());
            for (XmlElement bindExtension : bind.getExtensionElements()) {
                if (bindExtension instanceof Enable) {
                    return (Enable) bindExtension;
                }
            }
        }
        return null;
    }

    private static Resume getInlineResume(List<XmlElement> authenticateExtensions) {
        for (XmlElement extension : authenticateExtensions) {
            if (extension instanceof Resume) {
                return (Resume) extension;
            }
        }
        return null;
    }

    /**
     * Enable stream management inline with SASL2 and Bind 2.
     *
     * @param smId the ID of the stream management session.
     * @return the context of the walk through the state graph.
     */
    private WalkStateGraphContext enableStreamManagementInline(String smId) throws Exception {
        WalkStateGraphContext walkStateGraphContext = newWalkStateGraphContext();
        Sasl2AuthenticationHook hook = module.newInlineStreamManagementHook(walkStateGraphContext);
        List<XmlElement> extensions = newAuthenticateExtensions();
        hook.addAuthenticateExtensions(sasl2FeatureWithInlineStreamManagement(), null, extensions);

        connectionInternal.receive(new Sasl2Nonza.Success(null, JID, null));
        Bind2Elements.Bound bound = new Bind2Elements.Bound(null, Collections.singletonList(new Enabled(smId, true)));
        hook.onSasl2Success(sasl2Result(JID, bound), extensions);
        assertTrue(module.isSmEnabled());
        return walkStateGraphContext;
    }

    @Test
    public void streamManagementIsEnabledInline() throws Exception {
        WalkStateGraphContext walkStateGraphContext = newWalkStateGraphContext();
        Sasl2AuthenticationHook hook = module.newInlineStreamManagementHook(walkStateGraphContext);

        List<XmlElement> extensions = newAuthenticateExtensions();
        hook.addAuthenticateExtensions(sasl2FeatureWithInlineStreamManagement(), null, extensions);
        // Stream management is requested as part of the bind request. There is no stream to resume.
        Enable enable = getInlineEnable(extensions);
        assertTrue(enable.isResumeSet());
        assertNull(getInlineResume(extensions));
        assertEquals(1, extensions.size());

        // A stanza which was received before the success element is not counted by the server.
        connectionInternal.incomingStanzaHook.onIncomingStanzaProcessed();
        connectionInternal.receive(new Sasl2Nonza.Success(null, JID, null));
        // While this one is, as is the acknowledgement request.
        connectionInternal.incomingStanzaHook.onIncomingStanzaProcessed();
        connectionInternal.receive(AckRequest.INSTANCE);

        // Nothing happens until the authentication was completed.
        assertFalse(module.isSmEnabled());
        assertFalse(connectionInternal.hasPriorityElement());

        Bind2Elements.Bound bound = new Bind2Elements.Bound(null, Collections.singletonList(new Enabled(SM_ID, true)));
        hook.onSasl2Success(sasl2Result(JID, bound), extensions);

        assertTrue(module.isSmEnabled());
        assertTrue(module.isSmResumptionPossible());
        assertFalse(module.streamWasResumed());
        assertFalse(walkStateGraphContext.isStreamResumed());
        assertNull(connectionInternal.boundUser);

        AckAnswer ackAnswer = assertInstanceOf(AckAnswer.class, connectionInternal.pollPriorityElement());
        assertEquals(1, ackAnswer.getHandledCount());

        // The outgoing stanzas are tracked from now on.
        List<Stanza> acknowledged = new ArrayList<>();
        module.addStanzaAcknowledgedListener(acknowledged::add);
        Message message = message("first");
        handOver(message);
        connectionInternal.receive(new AckAnswer(1));
        assertEquals(Collections.singletonList(message), acknowledged);
    }

    /**
     * Like {@link #stanzaSentWhileResumptionIsPendingIsTracked()}, but for stream management which is enabled inline.
     * In this case, the stanzas are counted by the server after it sent the success element, while the result of the
     * request is applied later.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void stanzaSentWhileInlineRequestIsPendingIsTracked() throws Exception {
        List<Stanza> acknowledged = new ArrayList<>();
        module.addStanzaAcknowledgedListener(acknowledged::add);

        Sasl2AuthenticationHook hook = module.newInlineStreamManagementHook(newWalkStateGraphContext());
        List<XmlElement> extensions = newAuthenticateExtensions();
        hook.addAuthenticateExtensions(sasl2FeatureWithInlineStreamManagement(), null, extensions);
        connectionInternal.handOver(new Sasl2Nonza.Authenticate("ANONYMOUS", null, null, extensions));

        connectionInternal.receive(new Sasl2Nonza.Success(null, JID, null));
        Message sentWhileRequestPending = message("sent-while-request-pending");
        handOver(sentWhileRequestPending);

        Bind2Elements.Bound bound = new Bind2Elements.Bound(null, Collections.singletonList(new Enabled(SM_ID, true)));
        hook.onSasl2Success(sasl2Result(JID, bound), extensions);

        Message sentAfterwards = message("sent-afterwards");
        handOver(sentAfterwards);
        connectionInternal.receive(new AckAnswer(2));
        assertEquals(Arrays.asList(sentWhileRequestPending, sentAfterwards), acknowledged);
        assertNull(connectionInternal.connectionError);
    }

    /**
     * If the authentication an inline request is part of fails, then the connection stays connected. The request is
     * no longer pending, hence the stanzas which are sent from then on must not be considered as counted by the
     * server once a later request succeeds.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void stanzaSentAfterAbortedInlineRequestIsNotTracked() throws Exception {
        List<Stanza> acknowledged = new ArrayList<>();
        module.addStanzaAcknowledgedListener(acknowledged::add);

        Sasl2AuthenticationHook hook = module.newInlineStreamManagementHook(newWalkStateGraphContext());
        List<XmlElement> extensions = newAuthenticateExtensions();
        hook.addAuthenticateExtensions(sasl2FeatureWithInlineStreamManagement(), null, extensions);
        connectionInternal.handOver(new Sasl2Nonza.Authenticate("ANONYMOUS", null, null, extensions));
        // The authentication fails, so the state which arranged the inline request is reset.
        module.resetInlineRequest();
        handOver(message("sent-after-failed-authentication"));

        // The next authentication succeeds and stream management gets enabled inline.
        enableStreamManagementInline(SM_ID);
        Message sentAfterwards = message("sent-afterwards");
        handOver(sentAfterwards);
        connectionInternal.receive(new AckAnswer(1));
        assertEquals(Collections.singletonList(sentAfterwards), acknowledged);
        assertNull(connectionInternal.connectionError);
    }

    @Test
    public void streamIsResumedInline() throws Exception {
        enableStreamManagementInline(SM_ID);
        Message handled = message("handled");
        Message notHandled = message("not-handled");
        handOver(handled, notHandled);
        connectionInternal.incomingStanzaHook.onIncomingStanzaProcessed();
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());
        assertTrue(module.isDisconnectedButSmResumptionPossible());

        WalkStateGraphContext walkStateGraphContext = newWalkStateGraphContext();
        Sasl2AuthenticationHook hook = module.newInlineStreamManagementHook(walkStateGraphContext);
        List<XmlElement> extensions = newAuthenticateExtensions();
        hook.addAuthenticateExtensions(sasl2FeatureWithInlineStreamManagement(), null, extensions);
        // The resumption of the stream is requested, together with a new stream in case the resumption fails.
        Resume resume = getInlineResume(extensions);
        assertEquals(1, resume.getHandledCount());
        assertEquals(SM_ID, resume.getPrevId());
        assertTrue(getInlineEnable(extensions) != null);

        connectionInternal.receive(new Sasl2Nonza.Success(null, JID, null));
        // The server already acknowledges the stanzas which are sent again, before the authentication was completed
        // by the thread which performs the login. Well, it could not really know, but it shows that the nonzas which
        // are received in the meantime are processed after the result of the inline request.
        connectionInternal.receive(AckRequest.INSTANCE);
        assertFalse(module.isSmEnabled());
        assertFalse(connectionInternal.hasPriorityElement());

        // The server handled the first stanza.
        hook.onSasl2Success(sasl2Result(null, new Resumed(1, SM_ID)), extensions);

        assertTrue(module.isSmEnabled());
        assertTrue(module.streamWasResumed());
        assertTrue(walkStateGraphContext.isStreamResumed());
        // The resource of the resumed stream is bound.
        assertEquals(JID, connectionInternal.boundUser);

        AckAnswer ackAnswer = assertInstanceOf(AckAnswer.class, connectionInternal.pollAndHandOverPriorityElement());
        assertEquals(1, ackAnswer.getHandledCount());
        assertSame(notHandled, connectionInternal.pollAndHandOverPriorityElement());
        assertSame(AckRequest.INSTANCE, connectionInternal.pollAndHandOverPriorityElement());
        assertNull(connectionInternal.pollPriorityElement());
    }

    @Test
    public void newStreamIsEstablishedIfInlineResumptionFails() throws Exception {
        enableStreamManagementInline(SM_ID);
        Message handled = message("handled");
        Message notHandled = message("not-handled");
        handOver(handled, notHandled);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        WalkStateGraphContext walkStateGraphContext = newWalkStateGraphContext();
        Sasl2AuthenticationHook hook = module.newInlineStreamManagementHook(walkStateGraphContext);
        List<XmlElement> extensions = newAuthenticateExtensions();
        hook.addAuthenticateExtensions(sasl2FeatureWithInlineStreamManagement(), null, extensions);
        connectionInternal.receive(new Sasl2Nonza.Success(null, JID, null));

        // The server could not resume the stream, but it handled the first stanza. And it bound a resource, for which
        // it enabled stream management.
        final String newSmId = "another-sm-id";
        Bind2Elements.Bound bound = new Bind2Elements.Bound(null,
                        Collections.singletonList(new Enabled(newSmId, true)));
        hook.onSasl2Success(sasl2Result(JID, new Failed(null, null, 1L), bound), extensions);

        assertTrue(module.isSmEnabled());
        assertFalse(module.streamWasResumed());
        assertFalse(walkStateGraphContext.isStreamResumed());

        // The stanza which was not handled is sent again via the new stream.
        assertSame(notHandled, connectionInternal.pollAndHandOverPriorityElement());
        assertSame(AckRequest.INSTANCE, connectionInternal.pollAndHandOverPriorityElement());
        assertNull(connectionInternal.pollPriorityElement());

        // The new stream management session is in effect.
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());
        assertEquals(newSmId, module.prepareResume().getPrevId());
    }

    /**
     * If a part of the result of the inline requests is invalid, then the stanzas which were acknowledged by the parts
     * processed before it are still reported to the stanza acknowledged listeners.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void stanzasAcknowledgedBeforeInlineCounterErrorAreReported() throws Exception {
        List<Stanza> acknowledged = new ArrayList<>();
        module.addStanzaAcknowledgedListener(acknowledged::add);

        enableStreamManagementInline(SM_ID);
        Message handled = message("handled");
        Message notHandled = message("not-handled");
        handOver(handled, notHandled);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        Sasl2AuthenticationHook hook = module.newInlineStreamManagementHook(newWalkStateGraphContext());
        List<XmlElement> extensions = newAuthenticateExtensions();
        hook.addAuthenticateExtensions(sasl2FeatureWithInlineStreamManagement(), null, extensions);
        connectionInternal.receive(new Sasl2Nonza.Success(null, JID, null));
        // The server acknowledges a stanza of the new session, even though none was sent via the new stream. The
        // acknowledgement is processed together with the result of the inline requests.
        connectionInternal.receive(new AckAnswer(1));

        // The resumption fails, but the server reports that it handled the first stanza of the previous session.
        Bind2Elements.Bound bound = new Bind2Elements.Bound(null,
                        Collections.singletonList(new Enabled("another-sm-id", true)));
        assertThrows(StreamManagementCounterError.class,
                        () -> hook.onSasl2Success(sasl2Result(JID, new Failed(null, null, 1L), bound), extensions));

        assertEquals(Collections.singletonList(handled), acknowledged);
    }

    /**
     * If the stream was resumed inline, but an acknowledgement which was received in the meantime has an invalid
     * handled count, then the stream management session ends. The stanzas which the server reported as not handled
     * when it resumed the stream are sent again once the next stream was established.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void stanzasToSendAgainAreKeptIfCounterErrorFollowsInlineResumption() throws Exception {
        enableStreamManagementInline(SM_ID);
        Message notHandled = message("not-handled");
        handOver(notHandled);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        Sasl2AuthenticationHook hook = module.newInlineStreamManagementHook(newWalkStateGraphContext());
        List<XmlElement> extensions = newAuthenticateExtensions();
        hook.addAuthenticateExtensions(sasl2FeatureWithInlineStreamManagement(), null, extensions);
        connectionInternal.receive(new Sasl2Nonza.Success(null, JID, null));
        // The server acknowledges a stanza, even though none was sent via the resumed stream. The acknowledgement is
        // processed together with the result of the inline requests.
        connectionInternal.receive(new AckAnswer(1));

        // The stream is resumed, but the server did not handle the stanza, so it has to be sent again.
        assertThrows(StreamManagementCounterError.class,
                        () -> hook.onSasl2Success(sasl2Result(JID, new Resumed(0, SM_ID)), extensions));
        assertFalse(module.isSmResumptionPossible());

        module.prepareNewStream(false);
        module.handleStanzasOfPreviousSession();
        assertSame(notHandled, connectionInternal.pollAndHandOverPriorityElement());
        assertNull(connectionInternal.pollPriorityElement());
    }

    @Test
    public void unacknowledgedStanzasAreKeptIfInlineRequestsFail() throws Exception {
        enableStreamManagementInline(SM_ID);
        Message notHandled = message("not-handled");
        handOver(notHandled);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        Sasl2AuthenticationHook hook = module.newInlineStreamManagementHook(newWalkStateGraphContext());
        List<XmlElement> extensions = newAuthenticateExtensions();
        hook.addAuthenticateExtensions(sasl2FeatureWithInlineStreamManagement(), null, extensions);
        connectionInternal.receive(new Sasl2Nonza.Success(null, JID, null));

        // The server could neither resume the stream, nor enable stream management for the new stream.
        Bind2Elements.Bound bound = new Bind2Elements.Bound(null, Collections.singletonList(new Failed()));
        hook.onSasl2Success(sasl2Result(JID, new Failed(), bound), extensions);

        assertFalse(module.isSmEnabled());
        assertFalse(module.isSmResumptionPossible());
        assertFalse(connectionInternal.hasPriorityElement());

        // The stanza is sent again by the state which takes care of new streams.
        module.prepareNewStream(false);
        module.handleStanzasOfPreviousSession();
        assertSame(notHandled, connectionInternal.pollAndHandOverPriorityElement());
    }

    @Test
    public void unacknowledgedStanzasAreKeptIfInlineEnabledIsInvalid() throws Exception {
        enableStreamManagementInline(SM_ID);
        Message notHandled = message("not-handled");
        handOver(notHandled);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        WalkStateGraphContext walkStateGraphContext = newWalkStateGraphContext();
        Sasl2AuthenticationHook hook = module.newInlineStreamManagementHook(walkStateGraphContext);
        List<XmlElement> extensions = newAuthenticateExtensions();
        hook.addAuthenticateExtensions(sasl2FeatureWithInlineStreamManagement(), null, extensions);
        connectionInternal.receive(new Sasl2Nonza.Success(null, JID, null));

        // The server could not resume the stream. And its 'enabled' element for the new stream is invalid, as it
        // claims that the stream is resumable, but lacks the ID of the stream management session.
        Bind2Elements.Bound bound = new Bind2Elements.Bound(null,
                        Collections.singletonList(new Enabled(null, true)));
        assertThrows(SmackException.class,
                        () -> hook.onSasl2Success(sasl2Result(JID, new Failed(), bound), extensions));

        assertFalse(module.isSmEnabled());
        assertFalse(module.isSmResumptionPossible());
        // The server considers the stream as authenticated, hence the connection is shut down instantly once the walk
        // was unwound.
        assertTrue(walkStateGraphContext.isInstantShutdownIfWalkFailsRequested());

        // The stanza was not dropped, it is sent again by the state which takes care of new streams.
        module.prepareNewStream(false);
        module.handleStanzasOfPreviousSession();
        assertSame(notHandled, connectionInternal.pollAndHandOverPriorityElement());
    }

    /**
     * If the state of a new stream management session has to be dropped, because the server reported an invalid
     * handled count for it, then this does not affect the stanzas which were set aside from the previous session.
     * They are still sent again via the next stream.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void stanzasOfPreviousSessionAreKeptIfNewInlineSessionHasCounterError() throws Exception {
        enableStreamManagementInline(SM_ID);
        Message notHandled = message("not-handled");
        handOver(notHandled);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        WalkStateGraphContext walkStateGraphContext = newWalkStateGraphContext();
        Sasl2AuthenticationHook hook = module.newInlineStreamManagementHook(walkStateGraphContext);
        List<XmlElement> extensions = newAuthenticateExtensions();
        hook.addAuthenticateExtensions(sasl2FeatureWithInlineStreamManagement(), null, extensions);
        connectionInternal.receive(new Sasl2Nonza.Success(null, JID, null));
        // The server acknowledges a stanza of the new session, even though none was sent via the new stream. The
        // acknowledgement is processed together with the result of the inline requests.
        connectionInternal.receive(new AckAnswer(1));
        assertNull(connectionInternal.connectionError);

        // The server could not resume the stream, but it enabled stream management for the new stream.
        Bind2Elements.Bound bound = new Bind2Elements.Bound(null,
                        Collections.singletonList(new Enabled("another-sm-id", true)));
        StreamManagementCounterError counterError = assertThrows(StreamManagementCounterError.class,
                        () -> hook.onSasl2Success(sasl2Result(JID, new Failed(), bound), extensions));
        // The error is thrown, it is not reported as connection error.
        assertNull(connectionInternal.connectionError);
        assertFalse(module.isSmEnabled());
        assertFalse(module.isSmResumptionPossible());
        assertFalse(connectionInternal.hasPriorityElement());

        // The server considers the stream as authenticated, hence the connection is shut down instantly once the walk
        // was unwound.
        assertTrue(walkStateGraphContext.isInstantShutdownIfWalkFailsRequested());
        connectionInternal.connectionShutdownHook.afterDisconnect(true, counterError, Collections.emptyList());

        // The stanza of the first session is sent again once a new stream was established.
        module.prepareNewStream(false);
        module.handleStanzasOfPreviousSession();
        assertSame(notHandled, connectionInternal.pollAndHandOverPriorityElement());
        assertNull(connectionInternal.pollPriorityElement());
    }

    /**
     * Like {@link #stanzasOfPreviousSessionAreKeptIfNewInlineSessionHasCounterError()}, but stream management is not
     * enabled inline, and the invalid handled count is reported as connection error.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void stanzasOfPreviousSessionAreKeptIfNewSessionHasCounterError() throws Exception {
        enableStreamManagement(true);
        Message notHandled = message("not-handled");
        handOver(notHandled);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        // The stream can not be resumed.
        connectionInternal.handOver(module.prepareResume());
        connectionInternal.receive(new Failed());
        // Stream management is enabled for the new stream, which sets the stanza of the previous session aside.
        module.prepareNewStream(true);
        connectionInternal.handOver(new Enable(true));
        connectionInternal.receive(new Enabled("another-sm-id", true));
        // The server acknowledges a stanza of the new session, even though none was sent via the new stream, right
        // after it enabled stream management, that is, before the stanzas of the previous session are taken care of.
        connectionInternal.receive(new AckAnswer(1));
        assertInstanceOf(StreamManagementCounterError.class, connectionInternal.connectionError);
        assertFalse(module.isSmResumptionPossible());

        // The stanza of the first session is sent again once a new stream was established.
        module.prepareNewStream(false);
        module.handleStanzasOfPreviousSession();
        assertSame(notHandled, connectionInternal.pollAndHandOverPriorityElement());
        assertNull(connectionInternal.pollPriorityElement());
    }

    @Test
    public void handledCountIsRestoredIfAuthenticationWithInlineRequestFails() throws Exception {
        enableStreamManagementInline(SM_ID);
        connectionInternal.incomingStanzaHook.onIncomingStanzaProcessed();
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        Sasl2AuthenticationHook hook = module.newInlineStreamManagementHook(newWalkStateGraphContext());
        List<XmlElement> extensions = newAuthenticateExtensions();
        hook.addAuthenticateExtensions(sasl2FeatureWithInlineStreamManagement(), null, extensions);

        // A stanza and an acknowledgement are received, but then the authentication fails and the connection is
        // disconnected. What was received can not be trusted.
        connectionInternal.receive(new Sasl2Nonza.Success(null, JID, null));
        connectionInternal.incomingStanzaHook.onIncomingStanzaProcessed();
        connectionInternal.receive(new AckAnswer(42));
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());

        assertNull(connectionInternal.connectionError);
        assertTrue(module.isDisconnectedButSmResumptionPossible());
        assertEquals(1, module.prepareResume().getHandledCount());
    }

    /**
     * The JID of the stream management session must be recorded by the time the session becomes resumable, which is
     * when the server confirms that stream management is enabled. Otherwise, the JID would be unknown if the connection
     * is lost right after this.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void jidOfSessionIsRecordedWhenStreamManagementGetsEnabled() throws Exception {
        // This only processes the 'enabled' element of the server. It does not perform what the state which enables
        // stream management does afterwards.
        enableStreamManagement(true);
        connectionInternal.connectionShutdownHook.afterDisconnect(true, null, Collections.emptyList());
        assertTrue(module.isDisconnectedButSmResumptionPossible());

        WalkStateGraphContext walkStateGraphContext = newWalkStateGraphContext();
        Sasl2AuthenticationHook hook = module.newInlineStreamManagementHook(walkStateGraphContext);
        List<XmlElement> extensions = newAuthenticateExtensions();
        hook.addAuthenticateExtensions(sasl2FeatureWithInlineStreamManagement(), null, extensions);
        hook.onSasl2Success(sasl2Result(null, new Resumed(0, SM_ID)), extensions);

        assertTrue(walkStateGraphContext.isStreamResumed());
        assertEquals(JID, connectionInternal.boundUser);
    }

    @Test
    public void nothingIsRequestedInlineIfNotAnnounced() throws Exception {
        Sasl2AuthenticationHook hook = module.newInlineStreamManagementHook(newWalkStateGraphContext());
        Sasl2Feature sasl2Feature = new Sasl2Feature(Collections.singletonList("ANONYMOUS"),
                        Collections.singletonList(new Bind2Elements.Bind(Collections.emptySet())));

        List<XmlElement> extensions = newAuthenticateExtensions();
        XmlElement bind = extensions.get(0);
        hook.addAuthenticateExtensions(sasl2Feature, null, extensions);
        assertEquals(Collections.singletonList(bind), extensions);

        hook.onSasl2Success(sasl2Result(JID, new Bind2Elements.Bound(null)), extensions);
        assertFalse(module.isSmEnabled());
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
        private EntityFullJid boundUser;
        private int notifyWaitingThreadsCount;
        private int notifyAboutNewOutgoingElementsCount;
        private int asyncGoCount;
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
            when(connection.getUser()).thenReturn(JID);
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
            asyncGoCount++;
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
        public void onConnectionLostAfterStreamClosed(IOException e) {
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
            this.boundUser = boundUser;
        }

        @Override
        public void setUsedSaslMechanism(SASLMechanism mechanism) {
        }

        @Override
        public void waitForConditionOrThrowConnectionException(Supplier<Boolean> condition, String waitFor) {
        }

        @Override
        public void beginStreamTransition() {
        }

        @Override
        public void endStreamTransition() {
        }

        @Override
        public boolean isStreamTransitionInProgress() {
            return false;
        }

        @Override
        public boolean areXmppInputOutputFiltersSupported() {
            return false;
        }

        @Override
        public boolean mayRestartStreamAfterResourceBinding() {
            return false;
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
