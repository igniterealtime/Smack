/*
 *
 * Copyright 2019-2026 Florian Schmaus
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

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.jivesoftware.smack.ScheduledAction;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.SmackException.NotConnectedException;
import org.jivesoftware.smack.SmackException.NotLoggedInException;
import org.jivesoftware.smack.StanzaListener;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.XMPPException.StreamErrorException;
import org.jivesoftware.smack.bind2.Bind2Module.Bind2StateDescriptor;
import org.jivesoftware.smack.bind2.element.Bind2Elements;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection.AuthenticatedAndResourceBoundStateDescriptor;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection.AuthenticatedButUnboundStateDescriptor;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection.ResourceBindingStateDescriptor;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionModule;
import org.jivesoftware.smack.c2s.internal.ConnectionShutdownHook;
import org.jivesoftware.smack.c2s.internal.IncomingStanzaHook;
import org.jivesoftware.smack.c2s.internal.ModularXmppClientToServerConnectionInternal;
import org.jivesoftware.smack.c2s.internal.OutgoingElementHook;
import org.jivesoftware.smack.c2s.internal.WalkStateGraphContext;
import org.jivesoftware.smack.compression.CompressionModule.CompressionAfterBind2StateDescriptor;
import org.jivesoftware.smack.compression.CompressionModule.CompressionStateDescriptor;
import org.jivesoftware.smack.fast.FastModule.FastStateDescriptor;
import org.jivesoftware.smack.filter.StanzaFilter;
import org.jivesoftware.smack.fsm.LoginContext;
import org.jivesoftware.smack.fsm.State;
import org.jivesoftware.smack.fsm.StateDescriptor;
import org.jivesoftware.smack.fsm.StateTransitionResult;
import org.jivesoftware.smack.packet.AbstractStreamClose;
import org.jivesoftware.smack.packet.Nonza;
import org.jivesoftware.smack.packet.Stanza;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.packet.XmlElement;
import org.jivesoftware.smack.sasl.packet.Sasl2Feature;
import org.jivesoftware.smack.sasl.packet.Sasl2Nonza;
import org.jivesoftware.smack.sasl.sasl2.Sasl2Authentication.Sasl2AuthenticationResult;
import org.jivesoftware.smack.sasl.sasl2.Sasl2AuthenticationHook;
import org.jivesoftware.smack.sasl.sasl2.Sasl2Module.Sasl2AuthStateDescriptor;
import org.jivesoftware.smack.sasl.sasl2.Sasl2Module.Sasl2InitStateDescriptor;
import org.jivesoftware.smack.sasl.sasl2.internal.Sasl2AuthenticationContext;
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
import org.jivesoftware.smack.sm.predicates.Predicate;
import org.jivesoftware.smack.util.Objects;
import org.jivesoftware.smack.util.StringUtils;

import org.jxmpp.jid.EntityBareJid;
import org.jxmpp.jid.EntityFullJid;

/**
 * Stream Management (XEP-0198) for the modular connection. Stream management allows to acknowledge the reception of
 * stanzas and to resume the stream after the connection got interrupted, without losing stanzas.
 * <p>
 * Obtain the module of a connection via
 * {@link org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection#getConnectionModuleFor(Class)
 * getConnectionModuleFor(StreamManagementModuleDescriptor.class)}.
 * </p>
 * <p>
 * If the connection is terminated without closing the stream, for example because of a connection error or due an
 * {@link org.jivesoftware.smack.AbstractXMPPConnection#instantShutdown() instant shutdown}, then the stream stays
 * resumable for a while. In this state, stanzas can still be sent. They are delivered once the stream got resumed by
 * connecting and logging in again. If the stream can not be resumed, then the stanzas which have not been acknowledged
 * by the server are sent again after a new stream got established, unless a stanza dropped listener was added, see
 * {@link #addStanzaDroppedListener(StanzaListener)}.
 * </p>
 * <p>
 * If a stream on which stream management is enabled is closed orderly, no matter if by
 * {@link org.jivesoftware.smack.AbstractXMPPConnection#disconnect() disconnect()} or by the server, or if the server
 * terminates it with a stream error, or reports an invalid number of handled stanzas, then the stream management
 * session ends. The stanzas which have not been acknowledged by the server are discarded, without informing the stanza
 * dropped listeners, as the server possibly handled them. But the stanzas which were not sent at all, because the
 * close of the stream did not complete, for example because the connection was lost, or because of the error, are
 * taken care of like the unacknowledged stanzas of a stream which can not be resumed.
 * </p>
 * <p>
 * Note that the stanzas which are sent while the stream is resumable are also kept back after the connection got
 * connected again, as long as it did not log in: until the stream got resumed, or until a new stream got
 * established, only the stanzas which <code>connect()</code> and <code>login()</code> send themselves, like the
 * request to bind a resource, are sent. A stanza which is sent between <code>connect()</code> and
 * <code>login()</code> is kept back, no matter which thread sends it. This includes stanzas which are meant to be
 * sent prior the authentication, like the requests of in-band registration (XEP-0077). Such a request is not sent
 * before the connection logged in, hence its sender does not get a response in time. In order to send such stanzas
 * via a connection which has a resumable stream, see {@link #isDisconnectedButSmResumptionPossible()}, end the stream
 * management session first, by invoking
 * {@link org.jivesoftware.smack.AbstractXMPPConnection#disconnect() disconnect()} while the connection is
 * disconnected, that is, before it is connected again. Or use another connection.
 * </p>
 *
 * @see <a href="https://xmpp.org/extensions/xep-0198.html">XEP-0198: Stream Management</a>
 * @see StreamManagementModuleDescriptor
 */
public final class StreamManagementModule extends ModularXmppClientToServerConnectionModule<StreamManagementModuleDescriptor> {

    private static final Logger LOGGER = Logger.getLogger(StreamManagementModule.class.getName());

    /**
     * The maximum number of unacknowledged stanzas. If it is reached, then the outgoing queue of the connection is put
     * on hold until the server acknowledged some stanzas. As a result, the threads which send stanzas block once the
     * outgoing queue is full. Likewise, no further stanzas are accepted while the connection is disconnected but
     * resumable if this number is reached.
     */
    private static final int MAX_UNACKNOWLEDGED_STANZAS = 1024;

    /**
     * How long the outgoing queue of the connection is put on hold, while waiting for the server to acknowledge
     * stanzas, before the connection is considered to be broken. The reply timeout of the connection is added to this
     * value.
     */
    private static final long UNACKNOWLEDGED_STANZAS_WAIT_TIMEOUT_MILLIS = 60 * 1000;

    /**
     * If the number of unacknowledged stanzas reaches this mark, then an acknowledgement is requested from the
     * server, no matter what the request acknowledgement predicates say.
     */
    private static final int UNACKNOWLEDGED_STANZAS_HIGH_WATER_MARK = (int) (0.3 * MAX_UNACKNOWLEDGED_STANZAS);

    private enum PendingRequest {
        none,
        enable,
        resume,
    }

    /**
     * Guards the state of this module. The state is accessed by the thread which reads from the transport, by the
     * thread of the transport which writes, by the thread which performs the login, and by the threads of the user.
     * <p>
     * Note that the connection, with the exception of {@code notifyWaitingThreads()} and
     * {@code notifyAboutNewOutgoingElements()}, and code of the user must not be invoked while this lock is held.
     * </p>
     */
    private final Object smLock = new Object();

    private volatile boolean useSm;

    private volatile boolean useSmResumption;

    /**
     * The client's preferred maximum resumption time in seconds.
     */
    private volatile int smClientMaxResumptionTime;

    /**
     * The server's preferred maximum resumption time in seconds.
     */
    private volatile int smServerMaxResumptionTime = -1;

    /**
     * The ID of the stream management session, that is, of the stream that is currently resumable. This is the stream
     * we hold the state for in {@link #clientHandledStanzasCount}, {@link #serverHandledStanzasCount} and
     * {@link #unacknowledgedStanzas}. It is <code>null</code> if there is no resumable stream.
     */
    private String smSessionId;

    /**
     * The full JID which is bound to the stream management session.
     */
    private EntityFullJid smSessionJid;

    /**
     * The number of our stanzas the server reported as handled. For example, if the server sends
     * {@code <a h='42'/>}, then this is set to 42, after the acknowledged stanzas were removed from
     * {@link #unacknowledgedStanzas}.
     */
    private long serverHandledStanzasCount;

    /**
     * The number of stanzas of the server we handled, that is, the stanzas we received.
     */
    private long clientHandledStanzasCount;

    /**
     * The stanzas which were sent, or are about to be sent, but which have not been acknowledged by the server yet.
     */
    private final Deque<Stanza> unacknowledgedStanzas = new ArrayDeque<>();

    /**
     * The stanzas which have to be sent again. They are provided to the connection as priority elements, which means
     * that they are sent prior the stanzas in the outgoing queue of the connection.
     */
    private final Deque<Stanza> stanzasToResend = new ArrayDeque<>();

    /**
     * The user who sent the stanzas in {@link #unacknowledgedStanzas} and {@link #stanzasToResend}, or
     * <code>null</code> if there was none so far. Nothing prevents the user of a connection from logging in as a
     * different user later on.
     */
    private EntityBareJid stanzasOwner;

    /**
     * The stanzas which have not been acknowledged in a previous stream management session that could not be
     * resumed. They are either sent again, or handed to the stanza dropped listeners, once a new stream got
     * established, unless the new stream belongs to a different user.
     */
    private final Deque<StanzaOfPreviousSession> previouslyUnacknowledgedStanzas = new ArrayDeque<>();

    /**
     * A stanza of a previous stream management session, together with the user who sent it. Note that the user has
     * to be recorded per stanza, as the stanzas of one user may outlive the session of another user.
     */
    private static final class StanzaOfPreviousSession {
        private final Stanza stanza;
        private final EntityBareJid owner;

        private StanzaOfPreviousSession(Stanza stanza, EntityBareJid owner) {
            this.stanza = stanza;
            this.owner = owner;
        }
    }

    /**
     * Whether the connection is disconnected but the stream is resumable.
     */
    private boolean disconnectedButResumable;

    /**
     * The time the stream management session got disconnected, or a negative value if it is not disconnected.
     */
    private long disconnectTimestampMillis = -1;

    private volatile boolean smWasEnabledAtLeastOnce;

    private volatile boolean streamWasResumed;

    /**
     * Whether stream management is enabled on the current stream, that is, whether the server confirmed our request
     * to enable stream management, or to resume a stream.
     */
    private volatile boolean smEnabledOnCurrentStream;

    /**
     * Whether the outgoing stanzas of the current stream are recorded in {@link #unacknowledgedStanzas}. This starts
     * with the request to enable stream management, as this is the point from which on the server counts our stanzas.
     */
    private boolean trackingOutgoingStanzas;

    private boolean ackAnswerPending;

    private boolean ackRequestPending;

    /**
     * Set if the stanza which is currently handed to the transport is one of {@link #stanzasToResend}.
     */
    private boolean handingOverStanzaToResend;

    /**
     * Set from the time a request to resume the stream, or a request to enable stream management inline with SASL2,
     * is handed to the transport until its result was applied. Classic requests to enable stream management are not
     * affected by this, as the outgoing stanzas are recorded right after such a request.
     */
    private boolean resultOfRequestOnWirePending;

    /**
     * The stanzas which were handed to the transport while {@link #resultOfRequestOnWirePending} was set. Usually
     * there are none, as no stanzas are supposed to be sent while the connection is logging in. But if there are, then
     * the server counts them once it resumed the stream or enabled stream management, and so have we. Otherwise, the
     * number of handled stanzas the server reports would no longer match the unacknowledged stanzas.
     */
    private final Deque<Stanza> stanzasSentWhileRequestPending = new ArrayDeque<>();

    private boolean orderlyShutdownStarted;

    private boolean closingStreamElementHandedOver;

    /**
     * The scheduled action which reports a connection error if the server does not acknowledge our stanzas in time
     * while the outgoing queue of the connection is on hold. It is <code>null</code> if no stanza is withheld.
     */
    private ScheduledAction awaitingAcknowledgementsTimeout;

    /**
     * Incremented whenever {@link #awaitingAcknowledgementsTimeout} is scheduled or cancelled. This allows a
     * scheduled action to determine if it is outdated, in case it runs concurrently to its cancellation.
     */
    private long awaitingAcknowledgementsTimeoutGeneration;

    private PendingRequest pendingRequest = PendingRequest.none;

    /**
     * Whether a request to resume the stream management session was handed to the transport of the current
     * connection, that is, whether the server potentially received such a request via the current stream. Unlike
     * {@link #pendingRequest}, this is not reset if the state which issued the request is reset.
     */
    private boolean resumptionRequestedOnCurrentStream;

    /**
     * The response to the pending request, either {@link Enabled}, {@link Resumed} or {@link Failed}.
     */
    private volatile Nonza requestResponse;

    /**
     * Set while a request to resume the stream, or to enable stream management, which was sent inline with the SASL2
     * authentication is pending. That is, from the time the request is added to the SASL2 authenticate element until
     * the result of the authentication was processed.
     * <p>
     * The result of an inline request is part of the SASL2 success element. But this element is only to be trusted
     * after the authentication was completed by the thread performing the login, which may involve verifying the
     * server. In the meantime, the thread which reads from the connection may already receive further elements. Hence
     * the stream management nonzas which are received while an inline request is pending are deferred, and the number
     * of handled stanzas is restored if the authentication fails.
     * </p>
     */
    private boolean inlineRequestPending;

    /**
     * The value of {@link #clientHandledStanzasCount} when the inline request was issued.
     */
    private long clientHandledStanzasCountBeforeInlineRequest;

    /**
     * The value of {@link #clientHandledStanzasCount} when the SASL2 success element, which contains the result of
     * the inline request, was received. Or a negative value if it was not received yet.
     */
    private long clientHandledStanzasCountAtSasl2Success = -1;

    /**
     * The stream management nonzas which were received while an inline request was pending.
     */
    private final List<Nonza> deferredNonzas = new ArrayList<>();

    /**
     * These listeners are invoked for every stanza that got acknowledged.
     * <p>
     * We use a {@link ConcurrentLinkedQueue} here in order to allow the listeners to remove themselves after they have
     * been invoked.
     * </p>
     */
    private final Collection<StanzaListener> stanzaAcknowledgedListeners = new ConcurrentLinkedQueue<>();

    /**
     * These listeners are invoked for every stanza that got dropped.
     */
    private final Collection<StanzaListener> stanzaDroppedListeners = new ConcurrentLinkedQueue<>();

    /**
     * The registrations of the listeners which are invoked for an acknowledged stanza that has the given stanza ID. A
     * listener will only be invoked once and automatically removed after that, or once its registration expired.
     */
    private final Map<String, StanzaIdAcknowledgedListenerRegistration> stanzaIdAcknowledgedListeners =
                    new ConcurrentHashMap<>();

    /**
     * The registration of a listener by one call of addStanzaIdAcknowledgedListener(). Registrations are compared by
     * identity, so that the expiry of a registration does not remove a later registration for the same stanza ID, not
     * even one of the same listener.
     */
    private static final class StanzaIdAcknowledgedListenerRegistration {
        private final StanzaListener listener;

        private StanzaIdAcknowledgedListenerRegistration(StanzaListener listener) {
            this.listener = listener;
        }
    }

    /**
     * Predicates that determine if a stream management acknowledgement should be requested from the server. The set
     * retains the order in which the predicates were added, which is also the order in which they are invoked.
     */
    private final Set<StanzaFilter> requestAckPredicates = new CopyOnWriteArraySet<>();

    StreamManagementModule(StreamManagementModuleDescriptor moduleDescriptor,
                    ModularXmppClientToServerConnectionInternal connectionInternal) {
        super(moduleDescriptor, connectionInternal);

        useSm = moduleDescriptor.isEnabled();
        useSmResumption = moduleDescriptor.isResumptionEnabled();
        smClientMaxResumptionTime = moduleDescriptor.getPreferredResumptionTime();

        connectionInternal.addIncomingStanzaHook(new SmIncomingStanzaHook());
        connectionInternal.addOutgoingElementHook(new SmOutgoingElementHook());
        connectionInternal.addConnectionShutdownHook(new SmConnectionShutdownHook());

        // All changes of the stream management state which are caused by the server are performed by those listeners,
        // which are invoked by the thread reading from the connection. This ensures that, for example, a resumption
        // is processed before the next element of the stream.
        connectionInternal.addNonzaListener(Enabled.class, this::onEnabled);
        connectionInternal.addNonzaListener(Resumed.class, this::onResumed);
        connectionInternal.addNonzaListener(Failed.class, this::onFailed);
        connectionInternal.addNonzaListener(AckAnswer.class, this::onAckAnswer);
        connectionInternal.addNonzaListener(AckRequest.class, ackRequest -> onAckRequest());
        connectionInternal.addNonzaListener(Sasl2Nonza.Success.class, success -> onSasl2SuccessReceived());
    }

    // Incoming stream elements.

    private final class SmIncomingStanzaHook implements IncomingStanzaHook {
        @Override
        public void onIncomingStanzaProcessed() {
            synchronized (smLock) {
                clientHandledStanzasCount = SMUtils.incrementHeight(clientHandledStanzasCount);
            }
        }
    }

    private void onEnabled(Enabled enabled) {
        Exception exception = null;
        boolean ackRequested = false;
        synchronized (smLock) {
            if (pendingRequest != PendingRequest.enable) {
                LOGGER.warning("Ignoring unexpected " + enabled.toXML() + " received by " + connectionInternal.connection);
                return;
            }
            pendingRequest = PendingRequest.none;

            try {
                // The server starts to count the stanzas it sends after it sent 'enabled'. Note that the resource is
                // bound at this point, as stream management is enabled after the resource binding.
                applyEnabled(enabled, 0, connectionInternal.connection.getUser());
                requestResponse = enabled;
                ackRequested = ackRequestPending;
            } catch (SmackException.SmackMessageException e) {
                exception = e;
            }
        }

        if (exception != null) {
            connectionInternal.notifyConnectionError(exception);
            return;
        }

        if (ackRequested) {
            connectionInternal.notifyAboutNewOutgoingElements();
        }
        connectionInternal.notifyWaitingThreads();
    }

    /**
     * Apply the confirmation of the server that stream management is enabled.
     *
     * @param enabled the 'enabled' element of the server.
     * @param handledStanzasCount the number of stanzas we received since the server sent 'enabled'.
     * @param sessionJid the full JID which is bound to the stream.
     * @throws SmackException.SmackMessageException if the 'enabled' element is invalid.
     */
    private void applyEnabled(Enabled enabled, long handledStanzasCount, EntityFullJid sessionJid)
                    throws SmackException.SmackMessageException {
        assert Thread.holdsLock(smLock);

        // If the stream is not resumable, then the session ID is null.
        String sessionId = null;
        if (enabled.isResumeSet()) {
            sessionId = enabled.getId();
            if (StringUtils.isNullOrEmpty(sessionId)) {
                throw new SmackException.SmackMessageException(
                                "Stream Management 'enabled' element with resume attribute but without session id received");
            }
        }

        // The JID is recorded together with the session, as the session is resumable from now on. This is not
        // necessarily the JID the connection has when the stream is resumed: the user may have tried to login
        // differently in the meantime.
        smSessionId = sessionId;
        smSessionJid = sessionJid;
        // The stanzas which are recorded from now on are sent by this user. Note that the stanzas of a previous
        // session have been set aside at this point.
        stanzasOwner = sessionJid != null ? sessionJid.asEntityBareJid() : null;
        smServerMaxResumptionTime = enabled.getMaxResumptionTime();
        clientHandledStanzasCount = handledStanzasCount;
        disconnectTimestampMillis = -1;
        smWasEnabledAtLeastOnce = true;
        smEnabledOnCurrentStream = true;

        // No acknowledgements are requested prior stream management is enabled. Hence request one now, if many
        // stanzas were sent in the meantime.
        if (unacknowledgedStanzas.size() >= UNACKNOWLEDGED_STANZAS_HIGH_WATER_MARK) {
            ackRequestPending = true;
        }
    }

    private void onResumed(Resumed resumed) {
        StreamManagementException exception = null;
        List<Stanza> ackedStanzas = null;
        synchronized (smLock) {
            if (pendingRequest != PendingRequest.resume) {
                LOGGER.warning("Ignoring unexpected " + resumed.toXML() + " received by " + connectionInternal.connection);
                return;
            }
            pendingRequest = PendingRequest.none;

            try {
                ackedStanzas = applyResumed(resumed);
                requestResponse = resumed;
            } catch (StreamManagementException e) {
                exception = e;
            }
        }

        if (exception != null) {
            // This drops the stream management state, since the exception is a stream management exception.
            connectionInternal.notifyConnectionError(exception);
            return;
        }

        invokeStanzaAcknowledgedListeners(ackedStanzas);

        connectionInternal.notifyAboutNewOutgoingElements();
        connectionInternal.notifyWaitingThreads();
    }

    /**
     * Apply the confirmation of the server that the stream was resumed.
     *
     * @param resumed the 'resumed' element of the server.
     * @return the stanzas which are acknowledged by the server.
     * @throws StreamManagementException if the 'resumed' element does not match our stream management state.
     */
    private List<Stanza> applyResumed(Resumed resumed) throws StreamManagementException {
        assert Thread.holdsLock(smLock);

        if (!smSessionId.equals(resumed.getPrevId())) {
            throw new StreamIdDoesNotMatchException(smSessionId, resumed.getPrevId());
        }

        List<Stanza> ackedStanzas = processHandledCount(resumed.getHandledCount());

        // Send the stanzas which were not handled by the server again. This includes the stanzas which were sent
        // while the connection was disconnected.
        stanzasToResend.addAll(unacknowledgedStanzas);
        unacknowledgedStanzas.clear();

        // The stanzas which were sent since we requested the resumption were received by the server after it resumed
        // the stream. Hence the server counts them, and it does so prior the stanzas which are sent again.
        unacknowledgedStanzas.addAll(stanzasSentWhileRequestPending);
        stanzasSentWhileRequestPending.clear();
        resultOfRequestOnWirePending = false;

        trackingOutgoingStanzas = true;
        smEnabledOnCurrentStream = true;
        disconnectedButResumable = false;
        disconnectTimestampMillis = -1;

        return ackedStanzas;
    }

    private void onFailed(Failed failed) {
        List<Stanza> ackedStanzas = Collections.emptyList();
        synchronized (smLock) {
            if (pendingRequest == PendingRequest.none) {
                LOGGER.warning("Ignoring unexpected " + failed.toXML() + " received by " + connectionInternal.connection);
                return;
            }

            if (pendingRequest == PendingRequest.resume) {
                ackedStanzas = processHandledCountOfFailedResumption(failed);
                // The stanzas which were sent since we requested the resumption were sent via a stream which has no
                // resource bound. Treat them like the other stanzas the server did not handle.
                unacknowledgedStanzas.addAll(stanzasSentWhileRequestPending);
                stanzasSentWhileRequestPending.clear();
                resultOfRequestOnWirePending = false;
            }

            pendingRequest = PendingRequest.none;
            requestResponse = failed;
        }

        invokeStanzaAcknowledgedListeners(ackedStanzas);

        connectionInternal.notifyWaitingThreads();
    }

    private void onAckAnswer(AckAnswer ackAnswer) {
        StreamManagementCounterError counterError = null;
        List<Stanza> ackedStanzas = null;
        boolean outgoingQueueNoLongerOnHold;
        synchronized (smLock) {
            if (inlineRequestPending) {
                deferredNonzas.add(ackAnswer);
                return;
            }

            if (!smEnabledOnCurrentStream) {
                LOGGER.warning("Ignoring " + ackAnswer.toXML() + " received by " + connectionInternal.connection
                                + " while stream management is not enabled");
                return;
            }

            try {
                ackedStanzas = processHandledCount(ackAnswer.getHandledCount());
            } catch (StreamManagementCounterError e) {
                counterError = e;
            }

            outgoingQueueNoLongerOnHold = cancelAwaitingAcknowledgementsTimeoutIfNoLongerOnHold();
        }

        if (counterError != null) {
            // This drops the stream management state, since the exception is a stream management exception.
            connectionInternal.notifyConnectionError(counterError);
            return;
        }

        if (outgoingQueueNoLongerOnHold) {
            connectionInternal.notifyAboutNewOutgoingElements();
        }

        invokeStanzaAcknowledgedListeners(ackedStanzas);
    }

    private void onAckRequest() {
        synchronized (smLock) {
            if (inlineRequestPending) {
                deferredNonzas.add(AckRequest.INSTANCE);
                return;
            }

            if (!smEnabledOnCurrentStream) {
                LOGGER.warning("Ignoring stream management acknowledgement request received by "
                                + connectionInternal.connection + " while stream management is not enabled");
                return;
            }

            if (orderlyShutdownStarted) {
                // The final acknowledgement is, or was, sent together with the closing stream element.
                return;
            }

            ackAnswerPending = true;
        }

        connectionInternal.notifyAboutNewOutgoingElements();
    }

    /**
     * Process the number of handled stanzas reported by the server.
     *
     * @param handledCount the number of stanzas the server handled.
     * @return the stanzas which are acknowledged by this.
     * @throws StreamManagementCounterError if the server acknowledged more stanzas than there are unacknowledged ones.
     */
    private List<Stanza> processHandledCount(long handledCount) throws StreamManagementCounterError {
        assert Thread.holdsLock(smLock);

        // Note that the counter wraps around after 2^32-1.
        long ackedStanzasCount = SMUtils.calculateDelta(handledCount, serverHandledStanzasCount);

        // If the server acknowledged a stanza, then it must be in the unacknowledged stanzas queue. Note that this is
        // checked before the queue is modified, as not every caller considers this error to be fatal. In this case,
        // the unacknowledged stanzas must be retained.
        if (ackedStanzasCount > unacknowledgedStanzas.size()) {
            throw new StreamManagementCounterError(handledCount, serverHandledStanzasCount, ackedStanzasCount,
                            new ArrayList<>(unacknowledgedStanzas));
        }

        List<Stanza> ackedStanzas = new ArrayList<>((int) ackedStanzasCount);
        for (long i = 0; i < ackedStanzasCount; i++) {
            ackedStanzas.add(unacknowledgedStanzas.poll());
        }

        serverHandledStanzasCount = handledCount;

        return ackedStanzas;
    }

    /**
     * Process the number of handled stanzas the server reported together with the failure to resume the stream. Even
     * though the stream could not be resumed, the stanzas which were handled by the server do not need to be sent
     * again.
     *
     * @param failed the 'failed' element of the server.
     * @return the stanzas which are acknowledged by this.
     */
    private List<Stanza> processHandledCountOfFailedResumption(Failed failed) {
        assert Thread.holdsLock(smLock);

        Long handledCount = failed.getHandledCount();
        if (handledCount == null) {
            return Collections.emptyList();
        }

        try {
            return processHandledCount(handledCount);
        } catch (StreamManagementCounterError e) {
            // This is not fatal, it only means that all unacknowledged stanzas are sent again.
            LOGGER.log(Level.WARNING, "Ignoring the invalid number of handled stanzas reported by " + failed.toXML(), e);
            return Collections.emptyList();
        }
    }

    private void invokeStanzaAcknowledgedListeners(List<Stanza> ackedStanzas) {
        assert !Thread.holdsLock(smLock);

        if (ackedStanzas.isEmpty()) {
            return;
        }

        boolean atLeastOneStanzaAcknowledgedListener = false;
        if (!stanzaAcknowledgedListeners.isEmpty()) {
            atLeastOneStanzaAcknowledgedListener = true;
        } else if (!stanzaIdAcknowledgedListeners.isEmpty()) {
            // Otherwise we look for a matching id in the stanza *id* acknowledged listeners.
            for (Stanza ackedStanza : ackedStanzas) {
                String id = ackedStanza.getStanzaId();
                if (id != null && stanzaIdAcknowledgedListeners.containsKey(id)) {
                    atLeastOneStanzaAcknowledgedListener = true;
                    break;
                }
            }
        }

        // Only go async if there is a chance that some listener is invoked.
        if (!atLeastOneStanzaAcknowledgedListener) {
            return;
        }

        connectionInternal.asyncGo(() -> {
            for (Stanza ackedStanza : ackedStanzas) {
                for (StanzaListener listener : stanzaAcknowledgedListeners) {
                    invokeStanzaListener(listener, ackedStanza);
                }

                String id = ackedStanza.getStanzaId();
                if (StringUtils.isNullOrEmpty(id)) {
                    continue;
                }
                StanzaIdAcknowledgedListenerRegistration registration = stanzaIdAcknowledgedListeners.remove(id);
                if (registration != null) {
                    invokeStanzaListener(registration.listener, ackedStanza);
                }
            }
        });
    }

    private static void invokeStanzaListener(StanzaListener listener, Stanza stanza) {
        try {
            listener.processStanza(stanza);
        } catch (InterruptedException | NotConnectedException | NotLoggedInException e) {
            LOGGER.log(Level.FINER, "Received exception", e);
        } catch (RuntimeException e) {
            // The listeners are provided by the user. An exception of a listener must neither affect the other
            // listeners nor the thread which invokes them, which may be the thread that performs the login.
            LOGGER.log(Level.WARNING, "Stanza listener " + listener + " threw", e);
        }
    }

    // Outgoing stream elements.

    private final class SmOutgoingElementHook implements OutgoingElementHook {

        @Override
        public boolean hasPriorityElement() {
            synchronized (smLock) {
                if (closingStreamElementHandedOver) {
                    return false;
                }

                return ackAnswerPending || !stanzasToResend.isEmpty() || ackRequestPending;
            }
        }

        @Override
        public TopLevelStreamElement pollPriorityElement() {
            synchronized (smLock) {
                if (closingStreamElementHandedOver) {
                    // Nothing must be sent after the stream was closed.
                    return null;
                }

                if (ackAnswerPending) {
                    ackAnswerPending = false;
                    // Note that the answer is created right before it is sent, which means that it contains the most
                    // recent number of handled stanzas, and that multiple requests of the server are answered by one
                    // answer if they could not be answered in time.
                    return new AckAnswer(clientHandledStanzasCount);
                }

                Stanza stanzaToResend = stanzasToResend.poll();
                if (stanzaToResend != null) {
                    handingOverStanzaToResend = true;
                    if (stanzasToResend.isEmpty() && smEnabledOnCurrentStream) {
                        // Request an acknowledgement after the last stanza was sent again.
                        ackRequestPending = true;
                    }
                    return stanzaToResend;
                }

                if (ackRequestPending) {
                    ackRequestPending = false;
                    return AckRequest.INSTANCE;
                }

                return null;
            }
        }

        @Override
        public void onElementHandedToTransport(TopLevelStreamElement element) {
            boolean askRequestAckPredicates = false;
            synchronized (smLock) {
                if (element instanceof Stanza) {
                    Stanza stanza = (Stanza) element;
                    boolean isStanzaToResend = handingOverStanzaToResend;
                    handingOverStanzaToResend = false;

                    if (!trackingOutgoingStanzas) {
                        if (resultOfRequestOnWirePending) {
                            stanzasSentWhileRequestPending.add(stanza);
                        }
                        return;
                    }

                    // The stanza is recorded before it is sent, so it is not lost if sending it fails.
                    unacknowledgedStanzas.add(stanza);

                    // Do not request acknowledgements before the server confirmed that stream management is enabled.
                    // And an acknowledgement is requested after the last stanza was sent again, so there is no need
                    // to request one for every such stanza.
                    if (!smEnabledOnCurrentStream || isStanzaToResend) {
                        return;
                    }

                    // Request an acknowledgement if the number of unacknowledged stanzas reaches the high water
                    // mark, and if the maximum is reached, since no further stanzas are sent until the server
                    // acknowledged some.
                    final int unacknowledgedStanzasCount = unacknowledgedStanzas.size();
                    if (unacknowledgedStanzasCount == UNACKNOWLEDGED_STANZAS_HIGH_WATER_MARK
                                    || unacknowledgedStanzasCount >= MAX_UNACKNOWLEDGED_STANZAS) {
                        ackRequestPending = true;
                    } else {
                        // Otherwise the request acknowledgement predicates decide, which are asked below.
                        askRequestAckPredicates = true;
                    }
                } else if (element instanceof Enable) {
                    // The server counts the stanzas it receives after it received 'enable'. Hence our outgoing
                    // stanzas have to be recorded from now on.
                    trackingOutgoingStanzas = true;
                } else if (element instanceof Resume) {
                    // The server potentially receives the request from now on, even if it was given up in the
                    // meantime.
                    resumptionRequestedOnCurrentStream = true;
                    // If the server resumes the stream, then it counts the stanzas it receives after 'resume'. Note
                    // that the request may no longer be pending, if it was given up before it was sent.
                    if (pendingRequest == PendingRequest.resume) {
                        resultOfRequestOnWirePending = true;
                    }
                } else if (element instanceof Sasl2Nonza.Authenticate) {
                    // The same is true if the stream is resumed, or if stream management is enabled, inline.
                    if (inlineRequestPending) {
                        resultOfRequestOnWirePending = true;
                    }
                    if (((Sasl2Nonza.Authenticate) element).hasExtension(Resume.QNAME)) {
                        // The server potentially receives the inline request to resume the stream from now on.
                        resumptionRequestedOnCurrentStream = true;
                    }
                } else if (element instanceof AbstractStreamClose) {
                    closingStreamElementHandedOver = true;
                }
            }

            // The predicates may be provided by the user, hence they must not be invoked while the lock is held.
            if (!askRequestAckPredicates || !isAckRequestedFor((Stanza) element)) {
                return;
            }

            synchronized (smLock) {
                if (smEnabledOnCurrentStream) {
                    ackRequestPending = true;
                }
            }
        }

        @Override
        public boolean isOutgoingQueueOnHold() {
            synchronized (smLock) {
                if (!isHoldOfOutgoingQueueRequired()) {
                    return false;
                }

                // The connection only asks us if there is an element in its outgoing queue, which is withheld from now
                // on. Make sure that this does not last forever if the server does not acknowledge our stanzas. Note
                // that an acknowledgement was requested when the maximum of unacknowledged stanzas was reached. This
                // is not required once the stream is about to be closed, as the connection then ignores the hold.
                if (awaitingAcknowledgementsTimeout == null && !orderlyShutdownStarted) {
                    final long timeoutMillis = UNACKNOWLEDGED_STANZAS_WAIT_TIMEOUT_MILLIS
                                    + connectionInternal.connection.getReplyTimeout();
                    final long generation = ++awaitingAcknowledgementsTimeoutGeneration;
                    // Scheduled actions are run by a thread which is shared by multiple connections and hence must
                    // not block. But reporting a connection error shuts down the connection, which may block.
                    // Therefore the timeout is handled by another thread.
                    awaitingAcknowledgementsTimeout = connectionInternal.schedule(
                                    () -> connectionInternal.asyncGo(
                                                    () -> onAwaitingAcknowledgementsTimeout(generation, timeoutMillis)),
                                    timeoutMillis, TimeUnit.MILLISECONDS);
                }

                return true;
            }
        }

        @Override
        public boolean acceptsElementsWhileDisconnected() {
            synchronized (smLock) {
                return disconnectedButResumable && isResumptionTimeNotExceeded();
            }
        }

        @Override
        public boolean offerWhileDisconnected(TopLevelStreamElement element) {
            if (!(element instanceof Stanza)) {
                return false;
            }
            Stanza stanza = (Stanza) element;

            synchronized (smLock) {
                if (!disconnectedButResumable || !isResumptionTimeNotExceeded()) {
                    return false;
                }

                if (unacknowledgedStanzas.size() >= MAX_UNACKNOWLEDGED_STANZAS) {
                    return false;
                }

                // The stanza will be sent once the stream got resumed. Or, if the stream can not be resumed, after a
                // new stream was established.
                unacknowledgedStanzas.add(stanza);
                return true;
            }
        }
    }

    private boolean isHoldOfOutgoingQueueRequired() {
        assert Thread.holdsLock(smLock);

        // The stanzas are only acknowledged, which ends the hold, if stream management is enabled on the stream of
        // the connection. It is especially important to not hold the queue otherwise, as the elements which are
        // required to establish the stream are also sent via the queue.
        return smEnabledOnCurrentStream && unacknowledgedStanzas.size() >= MAX_UNACKNOWLEDGED_STANZAS;
    }

    /**
     * Cancel the awaiting acknowledgements timeout if the outgoing queue is no longer on hold.
     *
     * @return <code>true</code> if the outgoing queue was on hold, but no longer is.
     */
    private boolean cancelAwaitingAcknowledgementsTimeoutIfNoLongerOnHold() {
        assert Thread.holdsLock(smLock);

        if (awaitingAcknowledgementsTimeout == null || isHoldOfOutgoingQueueRequired()) {
            return false;
        }

        cancelAwaitingAcknowledgementsTimeout();
        return true;
    }

    private void cancelAwaitingAcknowledgementsTimeout() {
        assert Thread.holdsLock(smLock);

        if (awaitingAcknowledgementsTimeout == null) {
            return;
        }

        awaitingAcknowledgementsTimeout.cancel();
        awaitingAcknowledgementsTimeout = null;
        awaitingAcknowledgementsTimeoutGeneration++;
    }

    private void onAwaitingAcknowledgementsTimeout(long generation, long timeoutMillis) {
        synchronized (smLock) {
            if (generation != awaitingAcknowledgementsTimeoutGeneration) {
                // The timeout was cancelled in the meantime.
                return;
            }
            awaitingAcknowledgementsTimeout = null;
            awaitingAcknowledgementsTimeoutGeneration++;
        }

        // Note that this is deliberately not a stream management exception, as otherwise the stream management state
        // would be dropped. Instead, we want to try to resume the stream.
        IOException exception = new IOException("The server did not acknowledge any of the " + MAX_UNACKNOWLEDGED_STANZAS
                        + " unacknowledged stanzas within " + timeoutMillis + "ms");
        connectionInternal.notifyConnectionError(exception);
    }

    private boolean isAckRequestedFor(Stanza stanza) {
        for (StanzaFilter requestAckPredicate : requestAckPredicates) {
            try {
                if (requestAckPredicate.accept(stanza)) {
                    return true;
                }
            } catch (RuntimeException e) {
                // The predicates may be provided by the user, and they are invoked by a thread of the transport.
                LOGGER.log(Level.WARNING, "Request acknowledgement predicate " + requestAckPredicate + " threw", e);
            }
        }
        return false;
    }

    // Shutdown of the connection.

    private final class SmConnectionShutdownHook implements ConnectionShutdownHook {

        @Override
        public void beforeStreamClose() {
            synchronized (smLock) {
                orderlyShutdownStarted = true;
                // From now on the connection sends the elements which are left in its outgoing queue, even if we hold
                // the queue. Hence the timeout which limits the hold must not fire any more: it would report a
                // connection error for a connection which is about to be disconnected orderly.
                cancelAwaitingAcknowledgementsTimeout();
                if (smEnabledOnCurrentStream) {
                    // Send a final acknowledgement prior closing the stream.
                    ackAnswerPending = true;
                }
            }
        }

        @Override
        public void afterDisconnect(boolean instant, Exception cause, List<TopLevelStreamElement> unsentElements) {
            synchronized (smLock) {
                final boolean smWasEnabledOnStream = smEnabledOnCurrentStream;
                final boolean wasTrackingOutgoingStanzas = trackingOutgoingStanzas;
                final boolean resumptionWasRequestedOnStream = resumptionRequestedOnCurrentStream;

                // Reset the state which belongs to the stream of the connection that got disconnected.
                resumptionRequestedOnCurrentStream = false;
                smEnabledOnCurrentStream = false;
                trackingOutgoingStanzas = false;
                ackAnswerPending = false;
                ackRequestPending = false;
                handingOverStanzaToResend = false;
                orderlyShutdownStarted = false;
                closingStreamElementHandedOver = false;
                pendingRequest = PendingRequest.none;
                streamWasResumed = false;
                resultOfRequestOnWirePending = false;
                cancelAwaitingAcknowledgementsTimeout();
                abortInlineRequest();

                final boolean streamError = cause instanceof StreamErrorException;
                if (cause instanceof StreamManagementException || (streamError && smWasEnabledOnStream)) {
                    // The stream management state is no longer in sync with the one of the server, or the stream,
                    // and hence the stream management session, was terminated by the server.
                    if (smWasEnabledOnStream) {
                        // The stanzas which were not sent at all are kept, like if the stream was closed orderly, see
                        // below. But not if the state got out of sync while the stream was about to be resumed: the
                        // stanzas which were accepted while the connection was disconnected were not sent either, but
                        // they can not be told apart from the unacknowledged stanzas, which are dropped, and keeping
                        // the stanzas of the outgoing queue, which were sent later, would send them while dropping
                        // earlier ones. And if the results of the inline requests could not be applied, then the
                        // state was already dropped while they were processed, see onSasl2Success().
                        setAsideUnsentStanzas(unsentElements);
                    }
                    dropSmState();
                    return;
                }
                // Note that a stream error of a stream for which stream management was not enabled does not affect
                // the stream management session, which belongs to a previous stream. An example is a server which
                // terminates the new stream of a connection that is about to log in again. The exception is if the
                // resumption of the session was already requested via this stream, see below.

                if (!instant) {
                    if (smWasEnabledOnStream) {
                        // The stream was closed orderly, this ends the stream management session. Note that we drop
                        // the unacknowledged stanzas. Otherwise, for example, the unavailable presence, which is
                        // typically sent prior closing the stream, would be sent again. But the stanzas which were not
                        // sent at all, because the close did not complete, are kept. This has to happen before the
                        // state, which records who sent them, is dropped.
                        setAsideUnsentStanzas(unsentElements);
                        dropSmState();
                    } else {
                        // Usually everything was sent prior the stream was closed. But if not, then the stanzas we
                        // still wanted to send again must not stay priority elements, as otherwise they would be
                        // sent right after the next connection got connected, ahead of its stream open.
                        addToStanzasOfPreviousSession(stanzasToResend);
                        stanzasToResend.clear();
                    }
                    stanzasSentWhileRequestPending.clear();
                    return;
                }

                // The connection was terminated without closing the stream. Keep the stanzas which were not sent, so
                // that they are sent once the stream got resumed, or a new stream was established.
                if (wasTrackingOutgoingStanzas) {
                    unacknowledgedStanzas.addAll(stanzasToResend);
                } else {
                    addToStanzasOfPreviousSession(stanzasToResend);
                }
                stanzasToResend.clear();

                if (wasTrackingOutgoingStanzas || disconnectedButResumable) {
                    // We do not know if the server received the stanzas which were sent while we were waiting for
                    // the result of a request.
                    unacknowledgedStanzas.addAll(stanzasSentWhileRequestPending);

                    for (TopLevelStreamElement unsentElement : unsentElements) {
                        if (unsentElement instanceof Stanza) {
                            unacknowledgedStanzas.add((Stanza) unsentElement);
                        }
                    }
                }
                stanzasSentWhileRequestPending.clear();

                if (!smWasEnabledOnStream) {
                    // Stream management was not enabled on the stream of the connection, for example because the
                    // connection was disconnected before it could resume the stream. This does not change the state
                    // of the stream management session.
                    if (streamError && resumptionWasRequestedOnStream) {
                        // Unless the server terminated the stream after we requested to resume the session. We have
                        // to assume that it did so in response to the request. Therefore the session is not resumed
                        // again, as otherwise every further attempt to log in would fail the same way. The stanzas
                        // of the session are kept, they are taken care of once a new stream was established.
                        forgetSmSession();
                    }
                    return;
                }

                disconnectTimestampMillis = System.currentTimeMillis();
                disconnectedButResumable = smSessionId != null;
            }
        }

        @Override
        public void disconnectRequestedWhileDisconnected() {
            synchronized (smLock) {
                // The user gave up on the connection, so the stream is no longer resumed and no further stanzas are
                // accepted. The stanzas which have not been acknowledged are kept, like if the stream could not be
                // resumed: they are taken care of once a new stream was established.
                moveStanzasOfPreviousSession();
                forgetSmSession();
            }
        }
    }

    /**
     * Drop the stream management state. This ends the stream management session, which means that the stream can no
     * longer be resumed and that the unacknowledged stanzas of the session will not be sent again.
     * <p>
     * The stanzas which were set aside from an earlier session, in order to send them again via the next stream, are
     * kept: they are not part of the state of the session which is dropped. Only
     * {@link #handleStanzasOfPreviousSession()} disposes of them, once a new stream was established.
     * </p>
     */
    private void dropSmState() {
        assert Thread.holdsLock(smLock);

        forgetSmSession();
        unacknowledgedStanzas.clear();
        stanzasToResend.clear();
        stanzasSentWhileRequestPending.clear();
        stanzasOwner = null;
    }

    private void forgetSmSession() {
        assert Thread.holdsLock(smLock);

        smSessionId = null;
        smSessionJid = null;
        smServerMaxResumptionTime = -1;
        disconnectedButResumable = false;
        disconnectTimestampMillis = -1;
    }

    private boolean isResumptionTimeNotExceeded() {
        assert Thread.holdsLock(smLock);

        if (disconnectTimestampMillis < 0) {
            // The stream management session is not disconnected.
            return true;
        }

        long maxResumptionMillis = TimeUnit.SECONDS.toMillis(getMaxSmResumptionTime());
        return System.currentTimeMillis() - disconnectTimestampMillis <= maxResumptionMillis;
    }

    // The states.

    public static final class EnableStreamManagementStateDescriptor extends StateDescriptor {

        private EnableStreamManagementStateDescriptor() {
            super(StreamManagementModule.EnableStreamManagementState.class, 198);

            addPredeccessor(ResourceBindingStateDescriptor.class);
            // Stream management is also enabled if the resource was bound via Bind 2 (XEP-0386) as part of SASL2
            // (XEP-0388).
            addPredeccessor(Sasl2AuthStateDescriptor.class);
            // If the stream is compressed after the resource was bound via Bind 2, then stream management is enabled
            // afterwards.
            addPredeccessor(CompressionAfterBind2StateDescriptor.class);
            addSuccessor(AuthenticatedAndResourceBoundStateDescriptor.class);
            declarePrecedenceOver(AuthenticatedAndResourceBoundStateDescriptor.class);
        }

        @Override
        protected StreamManagementModule.EnableStreamManagementState constructState(ModularXmppClientToServerConnectionInternal connectionInternal) {
            // This is the trick: the module is constructed prior the states, so we get the actual state out of the module by fetching the module from the connection.
            StreamManagementModule smModule = connectionInternal.connection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);
            return smModule.constructEnableStreamMangementState(this, connectionInternal);
        }

    }

    private EnableStreamManagementState constructEnableStreamMangementState(
                    EnableStreamManagementStateDescriptor enableStreamManagementStateDescriptor,
                    ModularXmppClientToServerConnectionInternal connectionInternal) {
        return new EnableStreamManagementState(enableStreamManagementStateDescriptor, connectionInternal);
    }

    /**
     * The state which enables stream management for a new stream. It also takes care of the stanzas which have not
     * been acknowledged in a previous stream management session, which is why it may be entered even though stream
     * management can not be enabled.
     */
    private final class EnableStreamManagementState extends State {
        private EnableStreamManagementState(EnableStreamManagementStateDescriptor stateDescriptor,
                        ModularXmppClientToServerConnectionInternal connectionInternal) {
            super(stateDescriptor, connectionInternal);
        }

        @Override
        public StateTransitionResult.TransitionImpossible isTransitionToPossible(WalkStateGraphContext walkStateGraphContext) {
            if (!connectionInternal.isResourceBound()) {
                return new StateTransitionResult.TransitionImpossibleReason("No resource bound");
            }

            synchronized (smLock) {
                if (smEnabledOnCurrentStream) {
                    return new StateTransitionResult.TransitionImpossibleReason("Stream management is already enabled");
                }

                if (hasStanzasOfPreviousSession()) {
                    // We have to take care of the stanzas of the previous stream management session, even if stream
                    // management is, or can, not be enabled.
                    return null;
                }
            }

            if (!useSm) {
                return new StateTransitionResult.TransitionImpossibleReason("Stream management not enabled");
            }

            if (!isSmAvailable()) {
                return new StateTransitionResult.TransitionImpossibleReason("Stream management not supported or enabled by service");
            }

            return null;
        }

        @Override
        public StateTransitionResult.AttemptResult transitionInto(WalkStateGraphContext walkStateGraphContext)
                        throws SmackException, XMPPException, InterruptedException {
            final boolean enable = useSm && isSmAvailable();
            final boolean resume = useSmResumption;

            prepareNewStream(enable);

            StateTransitionResult.AttemptResult result;
            if (enable) {
                result = enableStreamManagement(resume);
            } else {
                result = new StateTransitionResult.Success("Stream management not enabled");
            }

            handleStanzasOfPreviousSession();

            return result;
        }

        private StateTransitionResult.AttemptResult enableStreamManagement(boolean resume)
                        throws SmackException, InterruptedException {
            // Note that our outgoing stanzas are recorded as soon as this 'enable' is handed to the transport.
            Enable enable = new Enable(resume, smClientMaxResumptionTime);
            connectionInternal.connection.sendNonza(enable);

            connectionInternal.waitForConditionOrThrowConnectionException(() -> requestResponse != null,
                            "stream management to be enabled");

            final Nonza response = requestResponse;
            if (response instanceof Failed) {
                Failed failed = (Failed) response;
                synchronized (smLock) {
                    // The server does not count our stanzas, so there is no point in recording them.
                    trackingOutgoingStanzas = false;
                    unacknowledgedStanzas.clear();
                }
                // That the server did not enable stream management is no reason to not login.
                return new StateTransitionResult.Failure("Server did not enable stream management: " + failed.toXML());
            }

            Enabled enabled = (Enabled) response;

            if (requestAckPredicates.isEmpty()) {
                // Assure that we have at least one predicate set up, so that we request acknowledgements from the
                // server and eventually flush some stanzas from the unacknowledged stanzas queue.
                requestAckPredicates.add(Predicate.forMessagesOrAfter5Stanzas());
            }

            String message = "Stream management enabled";
            if (enabled.isResumeSet()) {
                message += ", stream is resumable";
            }
            return new StateTransitionResult.Success(message);
        }

        @Override
        public void resetState() {
            // Note that this method is also invoked when the connection gets disconnected, prior the connection
            // shutdown hook. It must not reset the state of the stream management session.
            synchronized (smLock) {
                if (pendingRequest != PendingRequest.enable) {
                    return;
                }
                // We did not receive a response to our request to enable stream management.
                pendingRequest = PendingRequest.none;
                trackingOutgoingStanzas = false;
                unacknowledgedStanzas.clear();
            }
        }
    }

    /**
     * Prepare the stream management state for a new stream, that is, a stream which is not the resumption of a
     * previous stream.
     *
     * @param enable if stream management is going to be enabled for the new stream.
     */
    void prepareNewStream(boolean enable) {
        synchronized (smLock) {
            moveStanzasOfPreviousSession();
            forgetSmSession();

            if (enable) {
                serverHandledStanzasCount = 0;
                requestResponse = null;
                pendingRequest = PendingRequest.enable;
            }
        }
    }

    /**
     * Move what is left of a previous stream management session, that is, the stanzas which have not been
     * acknowledged by the server and those we wanted to send again, to the stanzas of the previous session.
     */
    private void moveStanzasOfPreviousSession() {
        assert Thread.holdsLock(smLock);

        addToStanzasOfPreviousSession(unacknowledgedStanzas);
        addToStanzasOfPreviousSession(stanzasToResend);
        unacknowledgedStanzas.clear();
        stanzasToResend.clear();
    }

    /**
     * Add the given stanzas, which are unacknowledged stanzas, stanzas we wanted to send again, or stanzas which were
     * left in the outgoing queue of the connection, to the stanzas of the previous session. This records the user who
     * sent them.
     *
     * @param stanzas the stanzas to add.
     */
    private void addToStanzasOfPreviousSession(Collection<Stanza> stanzas) {
        assert Thread.holdsLock(smLock);

        for (Stanza stanza : stanzas) {
            previouslyUnacknowledgedStanzas.add(new StanzaOfPreviousSession(stanza, stanzasOwner));
        }
    }

    /**
     * Set the stanzas which were not handed to the transport of the stream aside as stanzas of the previous session,
     * because the stream management session ends. These are the stanzas which were still to be sent again, and the
     * stanzas which were left in the outgoing queue of the connection. They were not sent via this stream, hence they
     * are sent again, or handed to the stanza dropped listeners, once the same user established a new stream.
     * <p>
     * All of them are set aside, in the order in which they would have been sent, presences included. This also
     * applies to unavailable presences, like the one of {@code disconnect()}: as the stanzas are sent again during the
     * login, before the initial presence of the new session, the presence which was sent last determines the presence
     * of the user until then, also towards the entities which received directed presence.
     * </p>
     * <p>
     * This has to be invoked before {@link #dropSmState()}, which discards the stanzas which were still to be sent
     * again, and the user who sent the stanzas.
     * </p>
     *
     * @param unsentElements the elements which were left in the outgoing queue of the connection.
     */
    private void setAsideUnsentStanzas(List<TopLevelStreamElement> unsentElements) {
        assert Thread.holdsLock(smLock);

        // The stanzas which were still to be sent again would have been sent ahead of the elements in the queue.
        List<TopLevelStreamElement> elements = new ArrayList<>(stanzasToResend);
        elements.addAll(unsentElements);
        stanzasToResend.clear();

        List<Stanza> stanzas = new ArrayList<>(elements.size());
        for (TopLevelStreamElement element : elements) {
            if (element instanceof Stanza) {
                stanzas.add((Stanza) element);
            }
        }
        addToStanzasOfPreviousSession(stanzas);
    }

    /**
     * Prepare the resumption of the stream.
     *
     * @return the resume nonza which has to be sent to the server.
     */
    Resume prepareResume() {
        synchronized (smLock) {
            requestResponse = null;
            pendingRequest = PendingRequest.resume;
            return new Resume(clientHandledStanzasCount, smSessionId);
        }
    }

    private boolean hasStanzasOfPreviousSession() {
        assert Thread.holdsLock(smLock);

        return !unacknowledgedStanzas.isEmpty() || !stanzasToResend.isEmpty()
                        || !previouslyUnacknowledgedStanzas.isEmpty();
    }

    /**
     * Take care of the stanzas which have not been acknowledged in a previous stream management session. If there are
     * stanza dropped listeners, then they are informed about the stanzas. Otherwise, the stanzas are sent again.
     * <p>
     * This only applies to the stanzas which were sent by the user of the new stream. The stanzas of a different user
     * are discarded: they must not be sent again via the new stream, as they would be sent in the name of the wrong
     * user. And for the same reason they are not handed to the stanza dropped listeners, which typically send the
     * stanzas again.
     * </p>
     */
    void handleStanzasOfPreviousSession() {
        // The listeners which are present now take care of all stanzas. Otherwise, if the last listener got removed
        // while the listeners are informed, for example by itself, then the remaining stanzas would neither be handed
        // to a listener nor be sent again.
        final List<StanzaListener> droppedListeners = new ArrayList<>(stanzaDroppedListeners);
        final boolean informStanzaDroppedListeners = !droppedListeners.isEmpty();
        final EntityFullJid connectionUser = connectionInternal.connection.getUser();

        List<Stanza> droppedStanzas;
        int stanzasOfDifferentUser = 0;
        synchronized (smLock) {
            if (previouslyUnacknowledgedStanzas.isEmpty()) {
                return;
            }

            // The user of the new stream. If stream management got enabled for the new stream, then this is the JID
            // of its session. Note that, if stream management was enabled inline, the user of the connection is not
            // necessarily set at this point.
            final EntityFullJid user = smSessionJid != null ? smSessionJid : connectionUser;
            if (user == null) {
                // There is no way to determine if the stanzas belong to the user of the stream, so keep them.
                return;
            }
            final EntityBareJid owner = user.asEntityBareJid();

            List<Stanza> stanzas = new ArrayList<>(previouslyUnacknowledgedStanzas.size());
            for (StanzaOfPreviousSession stanzaOfPreviousSession : previouslyUnacknowledgedStanzas) {
                if (stanzaOfPreviousSession.owner != null && !stanzaOfPreviousSession.owner.equals(owner)) {
                    stanzasOfDifferentUser++;
                    continue;
                }
                stanzas.add(stanzaOfPreviousSession.stanza);
            }
            previouslyUnacknowledgedStanzas.clear();

            if (!informStanzaDroppedListeners) {
                stanzasToResend.addAll(stanzas);
                stanzasOwner = owner;
                droppedStanzas = null;
            } else {
                droppedStanzas = stanzas;
            }
        }

        if (stanzasOfDifferentUser > 0) {
            LOGGER.warning("Discarding " + stanzasOfDifferentUser + " unacknowledged stanzas of "
                            + connectionInternal.connection + ", as they were sent by a different user");
        }

        if (droppedStanzas == null) {
            connectionInternal.notifyAboutNewOutgoingElements();
            return;
        }

        // Inform the listeners synchronously, so that they are able to send the stanzas again before the connection
        // signals that the login was successful.
        for (Stanza droppedStanza : droppedStanzas) {
            for (StanzaListener listener : droppedListeners) {
                invokeStanzaListener(listener, droppedStanza);
            }
        }
    }

    public static final class ResumeStreamStateDescriptor extends StateDescriptor {
        private ResumeStreamStateDescriptor() {
            super(StreamManagementModule.ResumeStreamState.class, 198);

            addPredeccessor(AuthenticatedButUnboundStateDescriptor.class);
            addSuccessor(AuthenticatedAndResourceBoundStateDescriptor.class);
            declarePrecedenceOver(ResourceBindingStateDescriptor.class);
            declareInferiorityTo(CompressionStateDescriptor.class);
        }

        @Override
        protected StreamManagementModule.ResumeStreamState constructState(ModularXmppClientToServerConnectionInternal connectionInternal) {
            StreamManagementModule smModule = connectionInternal.connection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);
            return smModule.constructResumeStreamState(this, connectionInternal);
        }

    }

    private ResumeStreamState constructResumeStreamState(
                    ResumeStreamStateDescriptor resumeStreamStateDescriptor,
                    ModularXmppClientToServerConnectionInternal connectionInternal) {
        return new ResumeStreamState(resumeStreamStateDescriptor, connectionInternal);
    }

    private final class ResumeStreamState extends State {
        private ResumeStreamState(ResumeStreamStateDescriptor stateDescriptor,
                        ModularXmppClientToServerConnectionInternal connectionInternal) {
            super(stateDescriptor, connectionInternal);
        }

        @Override
        public StateTransitionResult.TransitionImpossible isTransitionToPossible(WalkStateGraphContext walkStateGraphContext) {
            if (!useSm || !useSmResumption) {
                return new StateTransitionResult.TransitionImpossibleReason("Stream resumption not enabled");
            }

            synchronized (smLock) {
                if (smSessionId == null) {
                    return new StateTransitionResult.TransitionImpossibleReason("No resumable stream");
                }

                if (!isResumptionTimeNotExceeded()) {
                    return new StateTransitionResult.TransitionImpossibleReason("The maximum resumption time of the stream is exceeded");
                }
            }

            if (!isSmAvailable()) {
                return new StateTransitionResult.TransitionImpossibleReason("Stream management no longer supported or enabled by service");
            }

            return null;
        }

        @Override
        public StateTransitionResult.AttemptResult transitionInto(WalkStateGraphContext walkStateGraphContext)
                        throws SmackException, XMPPException, InterruptedException {
            Resume resume = prepareResume();
            connectionInternal.connection.sendNonza(resume);

            connectionInternal.waitForConditionOrThrowConnectionException(() -> requestResponse != null,
                            "stream to be resumed");

            final Nonza response = requestResponse;
            if (response instanceof Failed) {
                Failed failed = (Failed) response;
                synchronized (smLock) {
                    // The stream management session is gone. What is left of it are the unacknowledged stanzas,
                    // which are taken care of once a new stream was established.
                    forgetSmSession();
                }
                streamWasResumed = false;
                // Fall back to establishing a new stream.
                return new StateTransitionResult.Failure("Could not resume stream: " + failed.toXML());
            }

            // The resource of the resumed stream is still bound.
            EntityFullJid sessionJid;
            synchronized (smLock) {
                sessionJid = smSessionJid;
            }
            connectionInternal.setBoundUser(sessionJid);
            walkStateGraphContext.markStreamResumed();
            streamWasResumed = true;

            return new StateTransitionResult.Success("Stream resumed");
        }

        @Override
        public void resetState() {
            // Note that this method is also invoked when the connection gets disconnected, prior the connection
            // shutdown hook. It must not reset the state of the stream management session.
            resetResumeRequest();
        }
    }

    /**
     * Reset a request to resume the stream which is still pending, that is, which the server did not respond to.
     */
    void resetResumeRequest() {
        synchronized (smLock) {
            if (pendingRequest != PendingRequest.resume) {
                return;
            }
            // We did not receive a response to our request to resume the stream.
            pendingRequest = PendingRequest.none;
            giveUpWaitingForResultOfRequestOnWire();
        }
    }

    /**
     * Give up waiting for the result of a request which was, or is about to be, sent to the server, see
     * {@link #resultOfRequestOnWirePending}. Without this, the stanzas which are sent from now on would be considered
     * to be counted by the server, once a later request succeeds.
     */
    private void giveUpWaitingForResultOfRequestOnWire() {
        assert Thread.holdsLock(smLock);

        resultOfRequestOnWirePending = false;
        if (disconnectedButResumable) {
            // We do not know if the server received the stanzas which were sent while we were waiting for the result
            // of the request. They are sent again once the stream got resumed, or a new stream was established.
            unacknowledgedStanzas.addAll(stanzasSentWhileRequestPending);
        }
        stanzasSentWhileRequestPending.clear();
    }

    // Stream management inline with SASL2 (XEP-0388) and Bind 2 (XEP-0386), see XEP-0198 § 9.

    public static final class InlineStreamManagementStateDescriptor extends StateDescriptor {
        private InlineStreamManagementStateDescriptor() {
            super(StreamManagementModule.InlineStreamManagementState.class, 198);

            // Like FAST, this state only requires SASL2. It is entered after the Bind 2 and the FAST state, if those
            // are entered. Note that those states declare their precedence over this state, as otherwise they would be
            // skipped if this state was entered first.
            addPredeccessor(Sasl2InitStateDescriptor.class);
            addPredeccessor(Bind2StateDescriptor.class);
            addPredeccessor(FastStateDescriptor.class);
            addSuccessor(Sasl2AuthStateDescriptor.class);
            declarePrecedenceOver(Sasl2AuthStateDescriptor.class);
        }

        @Override
        protected StreamManagementModule.InlineStreamManagementState constructState(ModularXmppClientToServerConnectionInternal connectionInternal) {
            StreamManagementModule smModule = connectionInternal.connection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);
            return smModule.constructInlineStreamManagementState(this, connectionInternal);
        }
    }

    private InlineStreamManagementState constructInlineStreamManagementState(
                    InlineStreamManagementStateDescriptor inlineStreamManagementStateDescriptor,
                    ModularXmppClientToServerConnectionInternal connectionInternal) {
        return new InlineStreamManagementState(inlineStreamManagementStateDescriptor, connectionInternal);
    }

    /**
     * The state which arranges that the stream is resumed, and that stream management is enabled, inline with the
     * SASL2 authentication. It does not send anything itself, but takes part in the SASL2 authentication via a
     * {@link Sasl2AuthenticationHook}.
     */
    private final class InlineStreamManagementState extends State {
        private InlineStreamManagementState(InlineStreamManagementStateDescriptor stateDescriptor,
                        ModularXmppClientToServerConnectionInternal connectionInternal) {
            super(stateDescriptor, connectionInternal);
        }

        @Override
        public StateTransitionResult.TransitionImpossible isTransitionToPossible(WalkStateGraphContext walkStateGraphContext) {
            if (!useSm) {
                return new StateTransitionResult.TransitionImpossibleReason("Stream management not enabled");
            }

            Sasl2Feature sasl2Feature = connectionInternal.connection.getFeature(Sasl2Feature.QNAME);
            if (sasl2Feature == null) {
                return new StateTransitionResult.TransitionImpossibleReason("SASL 2 Feature not announced");
            }

            if (!isInlineResumptionAnnounced(sasl2Feature) && !isInlineEnableAnnounced(sasl2Feature)) {
                return new StateTransitionResult.TransitionImpossibleReason("Inline stream management not announced");
            }

            return null;
        }

        @Override
        public StateTransitionResult.AttemptResult transitionInto(WalkStateGraphContext walkStateGraphContext) {
            Sasl2AuthenticationContext sasl2AuthContext = walkStateGraphContext.get(Sasl2AuthenticationContext.class);
            if (sasl2AuthContext == null) {
                return new StateTransitionResult.Failure("SASL 2 authentication context not found in walk state graph context");
            }

            sasl2AuthContext.addHook(newInlineStreamManagementHook(walkStateGraphContext));

            return new StateTransitionResult.Success("Stream management configured for SASL2 authentication");
        }

        @Override
        public void resetState() {
            // Note that this method is also invoked when the connection gets disconnected. It only has an effect if
            // the authentication failed.
            resetInlineRequest();
        }
    }

    /**
     * Reset an inline request which is still pending, that is, whose authentication did not succeed.
     */
    void resetInlineRequest() {
        synchronized (smLock) {
            if (inlineRequestPending) {
                giveUpWaitingForResultOfRequestOnWire();
            }
            abortInlineRequest();
        }
    }

    private static boolean isInlineResumptionAnnounced(Sasl2Feature sasl2Feature) {
        // Note that we look for the feature by its qualified name, as it is not necessarily parsed into a
        // StreamManagementFeature if it appears as inline feature of SASL2.
        return sasl2Feature.hasInlineFeature(StreamManagementFeature.QNAME);
    }

    private static boolean isInlineEnableAnnounced(Sasl2Feature sasl2Feature) {
        XmlElement bindFeature = sasl2Feature.getInlineFeature(Bind2Elements.Bind.QNAME);
        if (!(bindFeature instanceof Bind2Elements.Bind)) {
            return false;
        }
        return ((Bind2Elements.Bind) bindFeature).getInlineFeatures().contains(StreamManagement.NAMESPACE);
    }

    /**
     * Abort a pending inline request, because the authentication it was part of did not succeed.
     */
    private void abortInlineRequest() {
        assert Thread.holdsLock(smLock);

        if (!inlineRequestPending) {
            return;
        }

        inlineRequestPending = false;
        deferredNonzas.clear();
        // The stanzas which were received in the meantime are not to be trusted.
        clientHandledStanzasCount = clientHandledStanzasCountBeforeInlineRequest;
    }

    private void onSasl2SuccessReceived() {
        synchronized (smLock) {
            if (!inlineRequestPending) {
                return;
            }
            // Remember the position of the success element in the stream. If stream management got enabled inline,
            // then this is the point from which on the server counts the stanzas it sends.
            clientHandledStanzasCountAtSasl2Success = clientHandledStanzasCount;
        }
    }

    /**
     * Create a new hook which takes part in a SASL2 authentication to resume the stream, and to enable stream
     * management, inline.
     *
     * @param walkStateGraphContext the context of the walk through the state graph which performs the authentication.
     * @return a new SASL2 authentication hook.
     */
    Sasl2AuthenticationHook newInlineStreamManagementHook(WalkStateGraphContext walkStateGraphContext) {
        return new InlineStreamManagementHook(walkStateGraphContext);
    }

    private final class InlineStreamManagementHook implements Sasl2AuthenticationHook {

        private final WalkStateGraphContext walkStateGraphContext;

        private InlineStreamManagementHook(WalkStateGraphContext walkStateGraphContext) {
            this.walkStateGraphContext = walkStateGraphContext;
        }

        @Override
        public void addAuthenticateExtensions(Sasl2Feature sasl2Feature, LoginContext loginContext,
                        List<XmlElement> extensions) {
            synchronized (smLock) {
                boolean inlineRequest = false;

                if (useSmResumption && smSessionId != null && isResumptionTimeNotExceeded()
                                && isInlineResumptionAnnounced(sasl2Feature)) {
                    extensions.add(new Resume(clientHandledStanzasCount, smSessionId));
                    inlineRequest = true;
                }

                // Stream management is enabled as part of the resource binding. Hence look for the bind request of
                // Bind 2, which may also be absent, and add our request to it. Note that the server ignores the bind
                // request if it is able to resume the stream.
                // Do not enable stream management inline if the stream may be restarted afterwards, which is the case if
                // it may get compressed. It depends on the server if stream management is still enabled then, and there is
                // no way to tell: ejabberd disables it, while Prosody does not. In this case, stream management is enabled
                // by EnableStreamManagementState, no matter if the stream is restarted in the end, which is only known
                // after the authentication.
                if (isInlineEnableAnnounced(sasl2Feature) && !connectionInternal.mayRestartStreamAfterResourceBinding()) {
                    for (ListIterator<XmlElement> it = extensions.listIterator(); it.hasNext();) {
                        XmlElement extension = it.next();
                        if (!(extension instanceof Bind2Elements.Bind)) {
                            continue;
                        }
                        Bind2Elements.Bind bind = (Bind2Elements.Bind) extension;

                        List<XmlElement> bindExtensions = new ArrayList<>(bind.getExtensionElements());
                        bindExtensions.add(new Enable(useSmResumption, smClientMaxResumptionTime));
                        it.set(new Bind2Elements.Bind(bind.getTag(), bindExtensions));
                        inlineRequest = true;
                        break;
                    }
                }

                if (inlineRequest) {
                    inlineRequestPending = true;
                    clientHandledStanzasCountBeforeInlineRequest = clientHandledStanzasCount;
                    clientHandledStanzasCountAtSasl2Success = -1;
                    deferredNonzas.clear();
                }
            }
        }

        @Override
        public void onSasl2Success(Sasl2AuthenticationResult result,
                        Collection<? extends XmlElement> authenticateExtensions) throws SmackException {
            boolean resumeRequested = false;
            boolean enableRequested = false;
            for (XmlElement extension : authenticateExtensions) {
                if (extension instanceof Resume) {
                    resumeRequested = true;
                } else if (extension instanceof Bind2Elements.Bind) {
                    for (XmlElement bindExtension : ((Bind2Elements.Bind) extension).getExtensionElements()) {
                        if (bindExtension instanceof Enable) {
                            enableRequested = true;
                        }
                    }
                }
            }

            final Sasl2Nonza.Success success = result.getSuccessNonza();
            // The results of the inline requests. Note that those are only typed if their providers are registered,
            // which is the case as the module descriptor registers them.
            final XmlElement resumed = success.getExtension(Resumed.QNAME);
            final XmlElement resumeFailed = success.getExtension(Failed.QNAME);
            XmlElement enabled = null;
            final XmlElement bound = success.getExtension(Bind2Elements.Bound.QNAME);
            if (bound instanceof Bind2Elements.Bound) {
                enabled = ((Bind2Elements.Bound) bound).getExtension(Enabled.QNAME);
            }

            boolean streamResumed = false;
            boolean streamManagementEnabled = false;
            boolean outgoingElements = false;
            EntityFullJid sessionJid = null;
            List<Stanza> ackedStanzas = new ArrayList<>();
            SmackException exception = null;
            synchronized (smLock) {
                if (!inlineRequestPending) {
                    return;
                }
                inlineRequestPending = false;

                try {
                    if (resumeRequested) {
                        if (resumed instanceof Resumed) {
                            ackedStanzas.addAll(applyResumed((Resumed) resumed));
                            streamResumed = true;
                            sessionJid = smSessionJid;
                        } else {
                            if (resumeFailed instanceof Failed) {
                                ackedStanzas.addAll(processHandledCountOfFailedResumption((Failed) resumeFailed));
                            }
                            // The stream management session is gone. What is left of it are the unacknowledged
                            // stanzas, which are taken care of once a new stream was established.
                            forgetSmSession();
                        }
                    }

                    if (!streamResumed && enableRequested && enabled instanceof Enabled) {
                        // A new stream was established and stream management got enabled for it.
                        moveStanzasOfPreviousSession();
                        forgetSmSession();
                        serverHandledStanzasCount = 0;

                        // The server counts the stanzas it sends after it sent 'enabled', which is part of the
                        // success element.
                        long handledStanzasCount = 0;
                        if (clientHandledStanzasCountAtSasl2Success >= 0) {
                            handledStanzasCount = SMUtils.calculateDelta(clientHandledStanzasCount,
                                            clientHandledStanzasCountAtSasl2Success);
                        }
                        applyEnabled((Enabled) enabled, handledStanzasCount, result.getBoundFullJid());
                        // Likewise, the server counts the stanzas it receives from now on. This includes the stanzas
                        // which were sent since we issued the request.
                        trackingOutgoingStanzas = true;
                        unacknowledgedStanzas.addAll(stanzasSentWhileRequestPending);
                        streamManagementEnabled = true;
                    }

                    // Process the stream management nonzas which were received in the meantime.
                    for (Nonza deferredNonza : deferredNonzas) {
                        if (!smEnabledOnCurrentStream) {
                            break;
                        }
                        if (deferredNonza instanceof AckAnswer) {
                            ackedStanzas.addAll(processHandledCount(((AckAnswer) deferredNonza).getHandledCount()));
                        } else if (deferredNonza instanceof AckRequest) {
                            ackAnswerPending = true;
                        }
                    }
                    outgoingElements = ackAnswerPending || ackRequestPending || !stanzasToResend.isEmpty();
                } catch (SmackException e) {
                    exception = e;
                    if (e instanceof StreamManagementException) {
                        // The stream management state is no longer in sync with the one of the server. Note that we
                        // must not report this as connection error, as this would shut down the connection while the
                        // state graph is walked. Instead the connection is shut down once the walk was unwound, see
                        // below.
                        if (smEnabledOnCurrentStream) {
                            // The stream was resumed, or stream management enabled, before a nonza which was received
                            // in the meantime got the state out of sync. The stanzas which were still to be sent again
                            // are kept, like if the session ends because of an error later on.
                            setAsideUnsentStanzas(Collections.emptyList());
                        }
                        dropSmState();
                    }
                    // Otherwise the server sent an invalid 'enabled' element. In both cases, the stanzas which were
                    // set aside from the previous session are kept, they are taken care of once a new stream was
                    // established.
                    smEnabledOnCurrentStream = false;
                    trackingOutgoingStanzas = false;
                } finally {
                    deferredNonzas.clear();
                    // The request is no longer pending, no matter if its result could be applied. If the stream was
                    // neither resumed nor stream management enabled, then the stanzas which were sent since we issued
                    // the request were sent via the new stream, without stream management.
                    stanzasSentWhileRequestPending.clear();
                    resultOfRequestOnWirePending = false;
                }
            }

            if (exception != null) {
                // The stanzas which were acknowledged before the error are no longer recorded, so this is the only
                // chance to report them. The element which caused the error did not acknowledge any.
                invokeStanzaAcknowledgedListeners(ackedStanzas);
                // The server accepted the authentication, hence the stream can not be used for another attempt to log
                // in.
                walkStateGraphContext.requestInstantShutdownIfWalkFails();
                throw exception;
            }

            if (streamResumed) {
                // The resource of the resumed stream is still bound.
                connectionInternal.setBoundUser(sessionJid);
                walkStateGraphContext.markStreamResumed();
                streamWasResumed = true;
            } else if (streamManagementEnabled) {
                if (requestAckPredicates.isEmpty()) {
                    requestAckPredicates.add(Predicate.forMessagesOrAfter5Stanzas());
                }
                handleStanzasOfPreviousSession();
            }

            invokeStanzaAcknowledgedListeners(ackedStanzas);

            if (outgoingElements) {
                connectionInternal.notifyAboutNewOutgoingElements();
            }
        }
    }

    // The API for the user.

    /**
     * Set if stream management should be enabled if the server supports it. This takes effect with the next login.
     *
     * @param useSm if stream management should be enabled.
     */
    public void setStreamManagementEnabled(boolean useSm) {
        this.useSm = useSm;
    }

    /**
     * Check if stream management will be enabled if the server supports it.
     *
     * @return <code>true</code> if stream management will be enabled.
     */
    public boolean isStreamManagementEnabled() {
        return useSm;
    }

    /**
     * Set if the resumption of streams should be requested when stream management is enabled. Note that enabling this
     * also enables stream management itself. This takes effect with the next login.
     *
     * @param useSmResumption if stream resumption should be enabled.
     */
    public void setStreamResumptionEnabled(boolean useSmResumption) {
        if (useSmResumption) {
            // Also enable stream management if stream resumption is enabled.
            setStreamManagementEnabled(true);
        }
        this.useSmResumption = useSmResumption;
    }

    /**
     * Check if the resumption of streams will be requested when stream management is enabled.
     *
     * @return <code>true</code> if stream resumption will be requested.
     */
    public boolean isStreamResumptionEnabled() {
        return useSmResumption;
    }

    /**
     * Set the preferred resumption time in seconds, which is announced to the server when stream management is
     * enabled.
     *
     * @param resumptionTime the preferred resumption time in seconds.
     */
    public void setPreferredResumptionTime(int resumptionTime) {
        smClientMaxResumptionTime = resumptionTime;
    }

    /**
     * Get the maximum resumption time in seconds after which a managed stream can be resumed.
     * <p>
     * This method will return {@link Integer#MAX_VALUE} if neither the client nor the server specify a maximum
     * resumption time. Be aware of integer overflows when using this value, e.g. do not add arbitrary values to it
     * without checking for overflows before.
     * </p>
     *
     * @return the maximum resumption time in seconds or {@link Integer#MAX_VALUE} if none set.
     */
    public int getMaxSmResumptionTime() {
        final int clientMaxResumptionTime = smClientMaxResumptionTime;
        final int serverMaxResumptionTime = smServerMaxResumptionTime;
        int clientResumptionTime = clientMaxResumptionTime > 0 ? clientMaxResumptionTime : Integer.MAX_VALUE;
        int serverResumptionTime = serverMaxResumptionTime > 0 ? serverMaxResumptionTime : Integer.MAX_VALUE;
        return Math.min(clientResumptionTime, serverResumptionTime);
    }

    /**
     * Returns true if Stream Management is supported by the server.
     *
     * @return true if Stream Management is supported by the server.
     */
    public boolean isSmAvailable() {
        // The stream features are not sufficient if stream management was enabled, or the stream resumed, inline with the
        // authentication: a server, like Prosody, may no longer announce stream management once it is enabled. And there
        // are no stream features after the stream was resumed inline, see XEP-0198 § 9.2.
        return smEnabledOnCurrentStream || connectionInternal.connection.hasFeature(StreamManagementFeature.QNAME);
    }

    /**
     * Returns true if Stream Management was successfully negotiated with the server for the current stream. Note that
     * this returns false while the connection is disconnected, even if the stream is resumable. See
     * {@link #isDisconnectedButSmResumptionPossible()} for the latter.
     *
     * @return true if Stream Management was negotiated.
     */
    public boolean isSmEnabled() {
        return smEnabledOnCurrentStream;
    }

    /**
     * Returns true if the stream was successfully resumed with help of Stream Management by the last login.
     *
     * @return true if the stream was resumed.
     */
    public boolean streamWasResumed() {
        return streamWasResumed;
    }

    /**
     * Returns true if the stream is resumable.
     *
     * @return true if the stream is resumable.
     */
    public boolean isSmResumptionPossible() {
        synchronized (smLock) {
            // There is no resumable stream available.
            if (smSessionId == null) {
                return false;
            }

            return isResumptionTimeNotExceeded();
        }
    }

    /**
     * Returns true if the connection is disconnected but resuming the stream via Stream Management is possible.
     *
     * @return true if disconnected but resumption is possible.
     */
    public boolean isDisconnectedButSmResumptionPossible() {
        synchronized (smLock) {
            return disconnectedButResumable && isResumptionTimeNotExceeded();
        }
    }

    /**
     * Send an unconditional Stream Management acknowledgement request to the server. This method does not block.
     *
     * @throws StreamManagementNotEnabledException if Stream Management is not enabled.
     */
    public void requestSmAcknowledgement() throws StreamManagementNotEnabledException {
        synchronized (smLock) {
            if (!smEnabledOnCurrentStream) {
                throw new StreamManagementNotEnabledException();
            }
            ackRequestPending = true;
        }

        connectionInternal.notifyAboutNewOutgoingElements();
    }

    /**
     * Send a unconditional Stream Management acknowledgment to the server. This method does not block.
     * <p>
     * See <a href="http://xmpp.org/extensions/xep-0198.html#acking">XEP-198: Stream Management § 4. Acks</a>:
     * "Either party MAY send an &lt;a/&gt; element at any time (e.g., after it has received a certain number of
     * stanzas, or after a certain period of time), even if it has not received an &lt;r/&gt; element from the other
     * party."
     * </p>
     *
     * @throws StreamManagementNotEnabledException if Stream Management is not enabled.
     */
    public void sendSmAcknowledgement() throws StreamManagementNotEnabledException {
        synchronized (smLock) {
            if (!smEnabledOnCurrentStream) {
                throw new StreamManagementNotEnabledException();
            }
            ackAnswerPending = true;
        }

        connectionInternal.notifyAboutNewOutgoingElements();
    }

    /**
     * Add a predicate for Stream Management acknowledgment requests.
     * <p>
     * Those predicates are used to determine when a Stream Management acknowledgement request is send to the server.
     * Some pre-defined predicates are found in the <code>org.jivesoftware.smack.sm.predicates</code> package.
     * </p>
     * <p>
     * If not predicate is configured, the {@link Predicate#forMessagesOrAfter5Stanzas()} will be used.
     * </p>
     * <p>
     * Note that the predicates are invoked by a thread of the connection's transport, right before the stanza is
     * sent. Hence they must not block.
     * </p>
     *
     * @param predicate the predicate to add.
     * @return if the predicate was not already active.
     */
    public boolean addRequestAckPredicate(StanzaFilter predicate) {
        return requestAckPredicates.add(predicate);
    }

    /**
     * Remove the given predicate for Stream Management acknowledgment request.
     *
     * @param predicate the predicate to remove.
     * @return true if the predicate was removed.
     */
    public boolean removeRequestAckPredicate(StanzaFilter predicate) {
        return requestAckPredicates.remove(predicate);
    }

    /**
     * Remove all predicates for Stream Management acknowledgment requests.
     */
    public void removeAllRequestAckPredicates() {
        requestAckPredicates.clear();
    }

    /**
     * Add a Stanza acknowledged listener.
     * <p>
     * Those listeners will be invoked every time a Stanza has been acknowledged by the server. The will not get
     * automatically removed. Consider using {@link #addStanzaIdAcknowledgedListener(String, StanzaListener)} when
     * possible.
     * </p>
     *
     * @param listener the listener to add.
     */
    public void addStanzaAcknowledgedListener(StanzaListener listener) {
        stanzaAcknowledgedListeners.add(listener);
    }

    /**
     * Remove the given Stanza acknowledged listener.
     *
     * @param listener the listener.
     * @return true if the listener was removed.
     */
    public boolean removeStanzaAcknowledgedListener(StanzaListener listener) {
        return stanzaAcknowledgedListeners.remove(listener);
    }

    /**
     * Remove all stanza acknowledged listeners.
     */
    public void removeAllStanzaAcknowledgedListeners() {
        stanzaAcknowledgedListeners.clear();
    }

    /**
     * Add a Stanza dropped listener.
     * <p>
     * Those listeners will be invoked every time a Stanza has been dropped due to a failed stream resumption, or
     * because the stream was not resumable. They will not get automatically removed. If at least one listener is
     * configured, no attempt will be made to retransmit the Stanzas.
     * </p>
     *
     * @param listener the listener to add.
     */
    public void addStanzaDroppedListener(StanzaListener listener) {
        stanzaDroppedListeners.add(listener);
    }

    /**
     * Remove the given Stanza dropped listener. Note that if the listeners are being informed about dropped stanzas
     * while the listener is removed, then it is still informed about the remaining ones of these stanzas.
     *
     * @param listener the listener.
     * @return true if the listener was removed.
     */
    public boolean removeStanzaDroppedListener(StanzaListener listener) {
        return stanzaDroppedListeners.remove(listener);
    }

    /**
     * Add a new Stanza ID acknowledged listener for the given ID.
     * <p>
     * The listener will be invoked if the stanza with the given ID was acknowledged by the server. It will
     * automatically be removed after the listener was run, or once the {@link #getMaxSmResumptionTime() maximum
     * resumption time}, but at most three hours, passed since it was added. If a listener replaces the listener of an
     * earlier call for the same ID, then it is removed after its own time, not after the time of the replaced one.
     * </p>
     *
     * @param id the stanza ID.
     * @param listener the listener to invoke.
     * @return the previous listener for this stanza ID or null.
     * @throws StreamManagementNotEnabledException if Stream Management is not enabled.
     */
    public StanzaListener addStanzaIdAcknowledgedListener(final String id, StanzaListener listener)
                    throws StreamManagementNotEnabledException {
        // Prevent users from adding callbacks that will never get removed.
        if (!smWasEnabledAtLeastOnce) {
            throw new StreamManagementNotEnabledException();
        }
        // Otherwise a null listener would only fail once the stanza got acknowledged.
        Objects.requireNonNull(listener, "listener must not be null");

        StanzaIdAcknowledgedListenerRegistration registration = new StanzaIdAcknowledgedListenerRegistration(listener);
        // Add the registration before its removal is scheduled, as a removal which ran first would leave the
        // registration in place forever.
        StanzaIdAcknowledgedListenerRegistration previous = stanzaIdAcknowledgedListeners.put(id, registration);

        // Remove the listener after max. 3 hours. Only this registration is removed, and not a later one for the same
        // stanza ID, which has its own removal, even if it has the same listener. The removal references the
        // registration only weakly, as it would otherwise keep the listener from being garbage collected until it runs,
        // even if the listener was invoked, removed or replaced long before. As long as the registration is in place,
        // the map references it.
        final int removeAfterSeconds = Math.min(getMaxSmResumptionTime(), 3 * 60 * 60);
        final WeakReference<StanzaIdAcknowledgedListenerRegistration> registrationReference = new WeakReference<>(
                        registration);
        connectionInternal.schedule(() -> {
            StanzaIdAcknowledgedListenerRegistration expiringRegistration = registrationReference.get();
            if (expiringRegistration != null) {
                stanzaIdAcknowledgedListeners.remove(id, expiringRegistration);
            }
        }, removeAfterSeconds, TimeUnit.SECONDS);

        return previous != null ? previous.listener : null;
    }

    /**
     * Remove the Stanza ID acknowledged listener for the given ID.
     *
     * @param id the stanza ID.
     * @return the removed listener, or null if there was no listener for the given stanza ID.
     */
    public StanzaListener removeStanzaIdAcknowledgedListener(String id) {
        StanzaIdAcknowledgedListenerRegistration registration = stanzaIdAcknowledgedListeners.remove(id);
        return registration != null ? registration.listener : null;
    }

    /**
     * Removes all Stanza ID acknowledged listeners.
     */
    public void removeAllStanzaIdAcknowledgedListeners() {
        stanzaIdAcknowledgedListeners.clear();
    }

}
