/*
 *
 * Copyright 2018-2026 Florian Schmaus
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
package org.jivesoftware.smack.c2s;

import java.io.IOException;
import java.net.InetAddress;
import java.security.cert.CertificateException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.net.ssl.SSLSession;

import org.jivesoftware.smack.AbstractXMPPConnection;
import org.jivesoftware.smack.NonzaCallback.NonzaListener;
import org.jivesoftware.smack.ScheduledAction;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.SmackException.NoResponseException;
import org.jivesoftware.smack.SmackException.NotConnectedException;
import org.jivesoftware.smack.SmackException.OutgoingQueueFullException;
import org.jivesoftware.smack.SmackException.SecurityRequiredByClientException;
import org.jivesoftware.smack.SmackException.SmackWrappedException;
import org.jivesoftware.smack.SmackFuture;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.XMPPException.FailedNonzaException;
import org.jivesoftware.smack.XMPPException.StreamErrorException;
import org.jivesoftware.smack.XMPPException.XMPPErrorException;
import org.jivesoftware.smack.XmppInputOutputFilter;
import org.jivesoftware.smack.c2s.XmppClientToServerTransport.LookupConnectionEndpointsFailed;
import org.jivesoftware.smack.c2s.XmppClientToServerTransport.LookupConnectionEndpointsResult;
import org.jivesoftware.smack.c2s.XmppClientToServerTransport.LookupConnectionEndpointsSuccess;
import org.jivesoftware.smack.c2s.internal.ConnectionShutdownHook;
import org.jivesoftware.smack.c2s.internal.IncomingStanzaHook;
import org.jivesoftware.smack.c2s.internal.ModularXmppClientToServerConnectionInternal;
import org.jivesoftware.smack.c2s.internal.OutgoingElementHook;
import org.jivesoftware.smack.c2s.internal.WalkStateGraphContext;
import org.jivesoftware.smack.fsm.ConnectionStateEvent;
import org.jivesoftware.smack.fsm.ConnectionStateMachineListener;
import org.jivesoftware.smack.fsm.LoginContext;
import org.jivesoftware.smack.fsm.NoOpState;
import org.jivesoftware.smack.fsm.State;
import org.jivesoftware.smack.fsm.StateDescriptor;
import org.jivesoftware.smack.fsm.StateDescriptorGraph;
import org.jivesoftware.smack.fsm.StateDescriptorGraph.GraphVertex;
import org.jivesoftware.smack.fsm.StateMachineException;
import org.jivesoftware.smack.fsm.StateTransitionResult;
import org.jivesoftware.smack.fsm.StateTransitionResult.AttemptResult;
import org.jivesoftware.smack.internal.AbstractStats;
import org.jivesoftware.smack.internal.SmackTlsContext;
import org.jivesoftware.smack.packet.AbstractStreamClose;
import org.jivesoftware.smack.packet.AbstractStreamOpen;
import org.jivesoftware.smack.packet.IQ;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.Nonza;
import org.jivesoftware.smack.packet.Presence;
import org.jivesoftware.smack.packet.Stanza;
import org.jivesoftware.smack.packet.StreamError;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.parsing.SmackParsingException;
import org.jivesoftware.smack.sasl.SASLErrorException;
import org.jivesoftware.smack.sasl.SASLMechanism;
import org.jivesoftware.smack.util.ArrayBlockingQueueWithShutdown;
import org.jivesoftware.smack.util.ExtendedAppendable;
import org.jivesoftware.smack.util.PacketParserUtils;
import org.jivesoftware.smack.util.StringUtils;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jxmpp.jid.DomainBareJid;
import org.jxmpp.jid.EntityFullJid;
import org.jxmpp.jid.parts.Resourcepart;
import org.jxmpp.util.XmppStringUtils;

/**
 * The superclass of Smack's Modular Connection Architecture.
 * <p>
 * <b>Note:</b> Everything related to the modular connection architecture is currently considered experimental and
 * should not be used in production. Use the mature {@code XMPPTCPConnection} if you do not feel adventurous.
 * </p>
 * <p>
 * Smack's modular connection architecture allows to extend a XMPP c2s (client-to-server) connection with additional
 * functionality by adding modules. Those modules extend the Finite State Machine (FSM) within the connection with new
 * states. Connection modules can either be
 * <ul>
 * <li>Transports</li>
 * <li>Extensions</li>
 * </ul>
 * <p>
 * Transports bind the XMPP XML stream to an underlying transport like TCP, WebSockets, BOSH, and allow for the
 * different particularities of transports like DirectTLS
 * (<a href="https://xmpp.org/extensions/xep-0368.html">XEP-0368</a>). This eventually means that a single transport
 * module can implement multiple transport mechanisms. For example the TCP transport module implements the RFC6120 TCP
 * and the XEP-0368 direct TLS TCP transport bindings.
 * </p>
 * <p>
 * Extensions allow for a richer functionality of the connection. Those include
 * <ul>
 * <li>Compression</li>
 *   <li><ul>
 *   <li>zlib ([XEP-0138](https://xmpp.org/extensions/xep-0138.html))</li>
 *   <li>[Efficient XML Interchange (EXI)](https://www.w3.org/TR/exi/)</li>
 *   </ul></li>
 * <li>Instant Stream Resumption ([XEP-0397](https://xmpp.org/extensions/xep-0397.html)</li>
 * <li>Bind2</li>
 * <li>Stream Management ([XEP-0198](https://xmpp.org/extensions/xep-0198.html)), provided by the
 * <code>smack-streammanagement</code> artifact</li>
 * </ul>
 * Note that not all extensions work with every transport. For example compression only works with TCP-based transport
 * bindings.
 * <p>
 * Connection modules are plugged into the the modular connection via their constructor. and they usually declare
 * backwards edges to some common, generic connection state of the FSM.
 * </p>
 * <p>
 * Modules and states always have an accompanying *descriptor* type. `ModuleDescriptor` and `StateDescriptor` exist
 * without an connection instance. They describe the module and state metadata, while their modules and states are
 * Instantiated once a modular connection is instantiated.
 * </p>
 */
public final class ModularXmppClientToServerConnection extends AbstractXMPPConnection {

    private static final Logger LOGGER = Logger.getLogger(
                    ModularXmppClientToServerConnectionConfiguration.class.getName());

    private final ArrayBlockingQueueWithShutdown<TopLevelStreamElement> outgoingElementsQueue = new ArrayBlockingQueueWithShutdown<>(
                    100, true);

    private volatile XmppClientToServerTransport activeTransport;

    private final List<ConnectionStateMachineListener> connectionStateMachineListeners = new CopyOnWriteArrayList<>();

    private boolean featuresReceived;

    /**
     * Whether the transport has sent our closing stream element.
     */
    private volatile boolean closingStreamSent;

    /**
     * Whether the transport lost the connection to the server after the server closed its stream. Our closing stream
     * element is not going to be sent in this case.
     */
    private volatile boolean connectionLostAfterStreamClosed;

    private final List<IncomingStanzaHook> incomingStanzaHooks = new CopyOnWriteArrayList<>();

    private final List<OutgoingElementHook> outgoingElementHooks = new CopyOnWriteArrayList<>();

    private final List<ConnectionShutdownHook> connectionShutdownHooks = new CopyOnWriteArrayList<>();

    /**
     * This lock is held while an outgoing element is retrieved for the transport and the outgoing element hooks are
     * notified about it. It is also held when the elements which have not been sent are collected at shutdown. This
     * guarantees that the hooks learn about the sent and the unsent elements in the order the elements were sent.
     */
    private final Object outgoingElementsHandoverLock = new Object();

    /**
     * Set while the connection is disconnected orderly, from the moment on its unavailable presence is sent, and at
     * the latest once the stream is about to be closed. In this case, the elements which are in the outgoing queue are
     * sent, together with the unavailable presence and the closing stream element, even if an outgoing element hook
     * holds the queue. Note that this includes the elements which other threads send until the queue is shut down.
     * This field is only written while the monitor of the connection is held.
     */
    private volatile boolean outgoingQueueHoldIgnored;

    /**
     * The closing stream element which is sent once all elements of the outgoing queue have been sent. It is not put
     * into the outgoing queue, as the queue may be full. This field is only accessed while the outgoing elements
     * handover lock is held, and it is set together with the shutdown of the outgoing queue.
     */
    private volatile AbstractStreamClose pendingClosingStreamElement;

    /**
     * Set once the closing stream element was handed to the transport, until the connection got disconnected. Nothing
     * must be sent after the closing stream element, hence no further elements, including the priority elements of
     * the outgoing element hooks, are handed to the transport from then on. This field is only accessed while the
     * outgoing elements handover lock is held.
     */
    private boolean closingStreamElementHandedOver;

    /**
     * Whether a stream transition is in progress, see
     * {@link ModularXmppClientToServerConnectionInternal#beginStreamTransition()}. This field is only written while the
     * outgoing elements handover lock is held.
     */
    private volatile boolean streamTransitionInProgress;

    /**
     * The elements which were sent as part of the current stream transition, and which have not been handed to the
     * transport yet. They do not use the outgoing queue, as they have to overtake the elements in it. This field is only
     * accessed while the outgoing elements handover lock is held.
     */
    private final Deque<TopLevelStreamElement> streamTransitionElements = new ArrayDeque<>();

    /**
     * Whether a resource has been bound on the current stream. Note that we can not use {@link #getUser()} for this,
     * as the user is not reset when the connection gets disconnected.
     */
    private volatile boolean resourceBound;

    /**
     * The thread which is currently establishing the stream of this connection, that is, the thread which performs
     * connect() or login(), if any. The stanzas this thread sends, like the request to bind a resource, are part of
     * establishing the stream.
     */
    private volatile Thread streamEstablishingThread;

    private GraphVertex<State> currentStateVertex;

    private List<State> walkFromDisconnectToAuthenticated;

    private final ModularXmppClientToServerConnectionConfiguration configuration;

    private final ModularXmppClientToServerConnectionInternal connectionInternal;

    private final Map<Class<? extends ModularXmppClientToServerConnectionModuleDescriptor>, ModularXmppClientToServerConnectionModule<? extends ModularXmppClientToServerConnectionModuleDescriptor>> connectionModules = new HashMap<>();

    private final Map<Class<? extends ModularXmppClientToServerConnectionModuleDescriptor>, XmppClientToServerTransport> transports = new HashMap<>();
    /**
     * This is one of those cases where the field is modified by one thread and read by another. We currently use
     * CopyOnWriteArrayList but should potentially use a VarHandle once Smack supports them.
     */
    private final List<XmppInputOutputFilter> inputOutputFilters = new CopyOnWriteArrayList<>();

    /**
     * The filters of the previous connection. This is volatile, as it is read by {@link #getFilterStats()} without
     * holding the monitor of this connection. The list must not be modified once it is assigned to this field.
     */
    private volatile List<XmppInputOutputFilter> previousInputOutputFilters;

    public ModularXmppClientToServerConnection(ModularXmppClientToServerConnectionConfiguration configuration) {
        super(configuration);

        this.configuration = configuration;

        // Construct the internal connection API.
        connectionInternal = new ModularXmppClientToServerConnectionInternal(this, getReactor(), debugger) {

            @Override
            public void parseAndProcessElement(String wrappedCompleteElement) {
                ModularXmppClientToServerConnection.this.parseAndProcessElement(wrappedCompleteElement);
            }

            @Override
            public void notifyConnectionError(Exception e) {
                ModularXmppClientToServerConnection.this.notifyConnectionError(e);
            }

            @Override
            public String onStreamOpen(XmlPullParser parser) {
                return ModularXmppClientToServerConnection.this.onStreamOpen(parser);
            }

            @Override
            public void onStreamClosed() {
                ModularXmppClientToServerConnection.this.onStreamClosed();
            }

            @Override
            public void onConnectionLostAfterStreamClosed(IOException e) {
                // Set this before the outgoing queue is checked and shut down below. A thread which shuts the queue
                // down and checks this afterwards, like the shutdown state, either sees this set, or the queue was
                // already shut down when it was checked here. The same applies to the threads which are woken up by
                // the shutdown of the queue.
                connectionLostAfterStreamClosed = true;

                // If the queue is not shut down yet, then it was the server which started to close the stream, and no
                // shutdown, like the one which onStreamClosed() started in response, shut the queue down yet.
                final boolean closingStartedByServer = !outgoingElementsQueue.isShutdown();

                if (closingStartedByServer) {
                    // Let the threads which wait for the server fail right away, instead of waiting until the reply
                    // timeout expired, for example connect() if the server closed the stream in response to our stream
                    // open. This is not reported as connection error, hence the connection listeners are not notified:
                    // the connection gets disconnected by the thread which onStreamClosed() started, once it got the
                    // monitor of the connection, or by a failing connect() itself. Note that this is set before the
                    // queue is shut down, so that a thread which fails because of the shutdown of the queue sees it,
                    // see loginInternal().
                    setCurrentConnectionExceptionAndNotify(e);
                }

                // Nothing is going to be sent any more. Shutting the queue down wakes up the threads which wait for
                // space in it, which would otherwise wait forever, as the queue may be full if the server stopped
                // reading. One of them may hold the monitor of the connection: the thread which disconnects the
                // connection because the server closed its stream sends the unavailable presence. A disconnect whose
                // unavailable presence can not be sent from now on disconnects the connection without it, see
                // disconnect(Presence). The queue is drained once the connection got disconnected.
                outgoingElementsQueue.shutdown();

                if (!closingStartedByServer) {
                    // Wake up our shutdown, which waits for our closing stream element to be sent.
                    notifyWaitingThreads();
                }
            }

            @Override
            public void fireFirstLevelElementSendListeners(TopLevelStreamElement element) {
                if (element instanceof AbstractStreamClose) {
                    closingStreamSent = true;
                    notifyWaitingThreads();
                }
                ModularXmppClientToServerConnection.this.firePacketSendingListeners(element);
            }

            @Override
            public void invokeConnectionStateMachineListener(ConnectionStateEvent connectionStateEvent) {
                ModularXmppClientToServerConnection.this.invokeConnectionStateMachineListener(connectionStateEvent);
            }

            @Override
            public XmlEnvironment getOutgoingStreamXmlEnvironment() {
                return outgoingStreamXmlEnvironment;
            }

            @Override
            public void addXmppInputOutputFilter(XmppInputOutputFilter xmppInputOutputFilter) {
                inputOutputFilters.add(0, xmppInputOutputFilter);
            }

            @Override
            public ListIterator<XmppInputOutputFilter> getXmppInputOutputFilterBeginIterator() {
                return inputOutputFilters.listIterator();
            }

            @Override
            public ListIterator<XmppInputOutputFilter> getXmppInputOutputFilterEndIterator() {
                return inputOutputFilters.listIterator(inputOutputFilters.size());
            }

            @Override
            public void waitForFeaturesReceived(String waitFor)
                            throws InterruptedException, SmackException, XMPPException {
                ModularXmppClientToServerConnection.this.waitForFeaturesReceived(waitFor);
            }

            @Override
            public void newStreamOpenWaitForFeaturesSequence(String waitFor)
                            throws InterruptedException, SmackException, XMPPException {
                ModularXmppClientToServerConnection.this.newStreamOpenWaitForFeaturesSequence(waitFor);
            }

            @Override
            public SmackTlsContext getSmackTlsContext() {
                return ModularXmppClientToServerConnection.this.getSmackTlsContext();
            }

            @Override
            public SSLSession getSslSession() {
                return ModularXmppClientToServerConnection.this.getSSLSession();
            }

            @Override
            public void prepareToWaitForFeaturesReceived() {
                ModularXmppClientToServerConnection.this.prepareToWaitForFeaturesReceived();
            }

            @Override
            public <SN extends Nonza, FN extends Nonza> SN sendAndWaitForResponse(Nonza nonza,
                            Class<SN> successNonzaClass, Class<FN> failedNonzaClass) throws NoResponseException,
                            NotConnectedException, FailedNonzaException, InterruptedException {
                return ModularXmppClientToServerConnection.this.sendAndWaitForResponse(nonza, successNonzaClass,
                                failedNonzaClass);
            }

            @Override
            public <SN extends Nonza, FN extends Nonza> SN sendAndWaitForResponse(Nonza nonza,
                            Collection<Class<? extends SN>> successNonzaClasses, Class<FN> failedNonzaClass) throws NoResponseException,
                            NotConnectedException, FailedNonzaException, InterruptedException {
                return ModularXmppClientToServerConnection.this.sendAndWaitForResponse(nonza, successNonzaClasses,
                                failedNonzaClass);
            }

            @Override
            public void asyncGo(Runnable runnable) {
                AbstractXMPPConnection.asyncGo(runnable);
            }

            @Override
            public void waitForConditionOrThrowConnectionException(Supplier<Boolean> condition, String waitFor)
                            throws InterruptedException, SmackWrappedException, NoResponseException {
                ModularXmppClientToServerConnection.this.waitForConditionOrThrowConnectionException(condition, waitFor);
            }

            @Override
            public void notifyWaitingThreads() {
                ModularXmppClientToServerConnection.this.notifyWaitingThreads();
            }

            @Override
            public void setCompressionEnabled(boolean compressionEnabled) {
                ModularXmppClientToServerConnection.this.compressionEnabled = compressionEnabled;
            }

            @Override
            public boolean areXmppInputOutputFiltersSupported() {
                final XmppClientToServerTransport transport = activeTransport;
                return transport != null && transport.supportsInputOutputFilters();
            }

            @Override
            public void beginStreamTransition() {
                assert Thread.currentThread().equals(streamEstablishingThread);
                synchronized (outgoingElementsHandoverLock) {
                    streamTransitionInProgress = true;
                }
            }

            @Override
            public void endStreamTransition() {
                synchronized (outgoingElementsHandoverLock) {
                    streamTransitionInProgress = false;
                }
                // Elements may have been held back.
                notifyAboutNewOutgoingElements();
            }

            @Override
            public boolean isStreamTransitionInProgress() {
                return streamTransitionInProgress;
            }

            @Override
            public void setTransport(XmppClientToServerTransport xmppTransport) {
                ModularXmppClientToServerConnection.this.activeTransport = xmppTransport;
                // This is not redundant with the reset performed by connect(): a transport may report the closing
                // stream element of the previous connection, or that it lost this connection, after connect() reset
                // the state. Everything reported from now on belongs to the connection which uses the given
                // transport.
                ModularXmppClientToServerConnection.this.closingStreamReceived = false;
                ModularXmppClientToServerConnection.this.connectionLostAfterStreamClosed = false;
                ModularXmppClientToServerConnection.this.connected = true;
            }

            @Override
            public void notifyDataReceived() {
                ModularXmppClientToServerConnection.this.notifyDataReceived();
            }

            @Override
            public boolean hasPendingOutgoingElements() {
                return ModularXmppClientToServerConnection.this.hasPendingOutgoingElements();
            }

            @Override
            public TopLevelStreamElement pollNextOutgoingElement() {
                return ModularXmppClientToServerConnection.this.pollNextOutgoingElement();
            }

            @Override
            public void notifyAboutNewOutgoingElements() {
                final XmppClientToServerTransport transport = activeTransport;
                if (transport != null) {
                    transport.notifyAboutNewOutgoingElements();
                }
            }

            @Override
            public void addIncomingStanzaHook(IncomingStanzaHook incomingStanzaHook) {
                incomingStanzaHooks.add(Objects.requireNonNull(incomingStanzaHook));
            }

            @Override
            public void addOutgoingElementHook(OutgoingElementHook outgoingElementHook) {
                outgoingElementHooks.add(Objects.requireNonNull(outgoingElementHook));
            }

            @Override
            public void addConnectionShutdownHook(ConnectionShutdownHook connectionShutdownHook) {
                connectionShutdownHooks.add(Objects.requireNonNull(connectionShutdownHook));
            }

            @Override
            public <N extends Nonza> void addNonzaListener(Class<N> nonzaClass, NonzaListener<N> nonzaListener) {
                buildNonzaCallback().listenFor(nonzaClass, nonzaListener).install();
            }

            @Override
            public ScheduledAction schedule(Runnable runnable, long delay, TimeUnit unit) {
                return AbstractXMPPConnection.schedule(runnable, delay, unit);
            }

            @Override
            public boolean isResourceBound() {
                return resourceBound;
            }

            @Override
            public boolean mayRestartStreamAfterResourceBinding() {
                for (ModularXmppClientToServerConnectionModule<?> connectionModule : connectionModules.values()) {
                    if (connectionModule.mayRestartStreamAfterResourceBinding()) {
                        return true;
                    }
                }
                return false;
            }

            @Override
            public void setBoundUser(EntityFullJid boundUser) {
                ModularXmppClientToServerConnection.this.user = Objects.requireNonNull(boundUser, "User JID must not be null");
                ModularXmppClientToServerConnection.this.xmppServiceDomain = boundUser.asDomainBareJid();
                ModularXmppClientToServerConnection.this.resourceBound = true;
            }

            @Override
            public void setUsedSaslMechanism(SASLMechanism mechanism) {
                ModularXmppClientToServerConnection.this.setUsedSaslMechanism(mechanism);
            }
        };

        // Construct the modules from the module descriptor. We do this before constructing the state graph, as the
        // modules are sometimes used to construct the states.
        for (ModularXmppClientToServerConnectionModuleDescriptor moduleDescriptor : configuration.moduleDescriptors) {
            Class<? extends ModularXmppClientToServerConnectionModuleDescriptor> moduleDescriptorClass = moduleDescriptor.getClass();
            ModularXmppClientToServerConnectionModule<? extends ModularXmppClientToServerConnectionModuleDescriptor> connectionModule = moduleDescriptor.constructXmppConnectionModule(
                            connectionInternal);
            connectionModules.put(moduleDescriptorClass, connectionModule);

            XmppClientToServerTransport transport = connectionModule.getTransport();
            // Not every module may provide a transport.
            if (transport != null) {
                transports.put(moduleDescriptorClass, transport);
            }
        }

        GraphVertex<StateDescriptor> initialStateDescriptorVertex = configuration.initialStateDescriptorVertex;
        // Convert the graph of state descriptors to a graph of states, bound to this very connection.
        currentStateVertex = StateDescriptorGraph.convertToStateGraph(initialStateDescriptorVertex, connectionInternal);
    }

    @SuppressWarnings({"unchecked", "TypeParameterUnusedInFormals"})
    public <CM extends ModularXmppClientToServerConnectionModule<? extends ModularXmppClientToServerConnectionModuleDescriptor>> CM getConnectionModuleFor(
                    Class<? extends ModularXmppClientToServerConnectionModuleDescriptor> descriptorClass) {
        return (CM) connectionModules.get(descriptorClass);
    }

    @Override
    protected void loginInternal(String username, String password, Resourcepart resource)
                    throws XMPPException, SmackException, IOException, InterruptedException {
        WalkStateGraphContext walkStateGraphContext = buildNewWalkTo(
                        AuthenticatedAndResourceBoundStateDescriptor.class).withLoginContext(username, password,
                                        resource).build();
        streamEstablishingThread = Thread.currentThread();
        try {
            walkStateGraph(walkStateGraphContext);
        } catch (IOException | SmackException | InterruptedException | XMPPException | RuntimeException e) {
            // Note that the connection is not shut down here if a connection error was reported, which is typically
            // what made the walk fail then. The thread which reported the error shuts the connection down once we
            // released the monitor of the connection, with the error as cause, and notifies the connection listeners.
            // If we shut the connection down first, then the connection shutdown hooks would not learn the cause, for
            // example a stream error, and the listeners would possibly not be notified. Likewise, if the server closed
            // its stream, then the thread which onStreamClosed() started disconnects the connection.
            if (walkStateGraphContext.isInstantShutdownIfWalkFailsRequested() && !hasCurrentConnectionException()
                            && !closingStreamReceived) {
                // The walk went back to the state in which the connection is connected but not authenticated, while
                // the server considers the stream as authenticated, or the authentication as still in progress. Such a
                // stream can not be used for another attempt to log in.
                instantShutdown(e);
            }
            throw e;
        } finally {
            streamEstablishingThread = null;
        }
    }

    private WalkStateGraphContext.Builder buildNewWalkTo(Class<? extends StateDescriptor> finalStateClass) {
        return WalkStateGraphContext.builder(currentStateVertex.getElement().getStateDescriptor().getClass(),
                        finalStateClass);
    }

    /**
     * Unwind the state. This will revert the effects of the state by calling {@link State#resetState()} prior issuing a
     * connection state event of {@link ConnectionStateEvent.StateRevertBackwardsWalk}.
     *
     * @param revertedState the state which is going to get reverted.
     */
    private void unwindState(State revertedState) {
        invokeConnectionStateMachineListener(new ConnectionStateEvent.StateRevertBackwardsWalk(revertedState));
        revertedState.resetState();
    }

    private void walkStateGraph(WalkStateGraphContext walkStateGraphContext)
                    throws XMPPException, IOException, SmackException, InterruptedException {
        // Save a copy of the current state
        GraphVertex<State> previousStateVertex = currentStateVertex;
        // This method is invoked recursively for every state which is entered by a walk. If no state was recorded as
        // walked yet, then the current state is the state where the walk starts.
        final boolean isStartStateOfWalk = walkStateGraphContext.getWalkLength() == 0;
        try {
            walkStateGraphInternal(walkStateGraphContext);
        } catch (IOException | SmackException | InterruptedException | XMPPException | RuntimeException e) {
            // Note that this also has to be done for a RuntimeException, which is potentially thrown by code that is
            // not part of Smack, for example by a SASL mechanism. Otherwise the connection would stay in a state from
            // which no further attempt to log in is possible.
            currentStateVertex = previousStateVertex;
            // Unwind the state. But only if it was entered by this walk, which is not the case for the state where the
            // walk started. For example, a failed login must not revert the "connected but unauthenticated" state, as
            // the connection is still connected.
            if (!isStartStateOfWalk) {
                State revertedState = currentStateVertex.getElement();
                unwindState(revertedState);
            }
            throw e;
        }
    }

    private void walkStateGraphInternal(WalkStateGraphContext walkStateGraphContext)
                    throws IOException, SmackException, InterruptedException, XMPPException {
        // Save a copy of the current state
        final GraphVertex<State> initialStateVertex = currentStateVertex;
        final State initialState = initialStateVertex.getElement();
        final StateDescriptor initialStateDescriptor = initialState.getStateDescriptor();

        walkStateGraphContext.recordWalkTo(initialState);

        // Check if this is the walk's final state.
        if (walkStateGraphContext.isWalksFinalState(initialStateDescriptor)) {
            // If this is used as final state, then it should be marked as such.
            assert initialStateDescriptor.isFinalState();

            // We reached the final state.
            invokeConnectionStateMachineListener(new ConnectionStateEvent.FinalStateReached(initialState));
            return;
        }

        List<GraphVertex<State>> outgoingStateEdges = initialStateVertex.getOutgoingEdges();

        // See if we need to handle mandatory intermediate states.
        GraphVertex<State> mandatoryIntermediateStateVertex = walkStateGraphContext.maybeReturnMandatoryImmediateState(
                        outgoingStateEdges);
        if (mandatoryIntermediateStateVertex != null) {
            StateTransitionResult reason = attemptEnterState(mandatoryIntermediateStateVertex, walkStateGraphContext);

            if (reason instanceof StateTransitionResult.Success) {
                walkStateGraph(walkStateGraphContext);
                return;
            }

            // We could not enter a mandatory intermediate state. Throw here.
            throw new StateMachineException.SmackMandatoryStateFailedException(
                            mandatoryIntermediateStateVertex.getElement(), reason);
        }

        for (Iterator<GraphVertex<State>> it = outgoingStateEdges.iterator(); it.hasNext();) {
            GraphVertex<State> successorStateVertex = it.next();
            State successorState = successorStateVertex.getElement();

            // Ignore successorStateVertex if the only way to the final state is via the initial state. This happens
            // typically if we are in the ConnectedButUnauthenticated state on the way to ResourceboundAndAuthenticated,
            // where we do not want to walk via InstantShutdown/Shutdown in a cycle over the initial state towards this
            // state.
            if (walkStateGraphContext.wouldCauseCycle(successorStateVertex)) {
                // Ignore this successor.
                invokeConnectionStateMachineListener(new ConnectionStateEvent.TransitionIgnoredDueCycle(
                                initialStateVertex, successorStateVertex));
            } else {
                StateTransitionResult result = attemptEnterState(successorStateVertex, walkStateGraphContext);

                if (result instanceof StateTransitionResult.Success) {
                    break;
                }

                // If attemptEnterState did not throw and did not return a value of type TransitionSuccessResult, then
                // we
                // just record this value and go on from there. Note that reason may be null, which is returned by
                // attemptEnterState in case the state was already successfully handled. If this is the case, then we
                // don't
                // record it.
                if (result != null) {
                    walkStateGraphContext.recordFailedState(successorState, result);
                }
            }

            if (!it.hasNext()) {
                throw StateMachineException.SmackStateGraphDeadEndException.from(walkStateGraphContext,
                                initialStateVertex);
            }
        }

        // Walk the state graph by recursion.
        walkStateGraph(walkStateGraphContext);
    }

    /**
     * Attempt to enter a state. Note that this method may return <code>null</code> if this state can be safely ignored.
     *
     * @param successorStateVertex the successor state vertex.
     * @param walkStateGraphContext the "walk state graph" context.
     * @return A state transition result or <code>null</code> if this state can be ignored.
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws IOException if an I/O error occurred.
     * @throws InterruptedException if the calling thread was interrupted.
     */
    private StateTransitionResult attemptEnterState(GraphVertex<State> successorStateVertex,
                    WalkStateGraphContext walkStateGraphContext)
                    throws SmackException, XMPPException, IOException, InterruptedException {
        final GraphVertex<State> initialStateVertex = currentStateVertex;
        final State initialState = initialStateVertex.getElement();
        final State successorState = successorStateVertex.getElement();
        final StateDescriptor successorStateDescriptor = successorState.getStateDescriptor();

        if (!successorStateDescriptor.isMultiVisitState()
                        && walkStateGraphContext.stateAlreadyVisited(successorState)) {
            // This can happen if a state leads back to the state where it originated from. See for example the
            // 'Compression' state. We return 'null' here to signal that the state can safely be ignored.
            return null;
        }

        if (successorStateDescriptor.isNotImplemented()) {
            StateTransitionResult.TransitionImpossibleBecauseNotImplemented transtionImpossibleBecauseNotImplemented = new StateTransitionResult.TransitionImpossibleBecauseNotImplemented(
                            successorStateDescriptor);
            invokeConnectionStateMachineListener(new ConnectionStateEvent.TransitionNotPossible(initialState,
                            successorState, transtionImpossibleBecauseNotImplemented));
            return transtionImpossibleBecauseNotImplemented;
        }

        final StateTransitionResult.AttemptResult transitionAttemptResult;
        try {
            StateTransitionResult.TransitionImpossible transitionImpossible = successorState.isTransitionToPossible(
                            walkStateGraphContext);
            if (transitionImpossible != null) {
                invokeConnectionStateMachineListener(new ConnectionStateEvent.TransitionNotPossible(initialState,
                                successorState, transitionImpossible));
                return transitionImpossible;
            }

            invokeConnectionStateMachineListener(
                            new ConnectionStateEvent.AboutToTransitionInto(initialState, successorState));
            transitionAttemptResult = successorState.transitionInto(walkStateGraphContext);
        } catch (SmackException | IOException | InterruptedException | XMPPException | RuntimeException e) {
            // Unwind the state here too, since this state will not be unwound by walkStateGraph(), as it will not
            // become a predecessor state in the walk.
            unwindState(successorState);
            throw e;
        }
        if (transitionAttemptResult instanceof StateTransitionResult.Failure) {
            StateTransitionResult.Failure transitionFailureResult = (StateTransitionResult.Failure) transitionAttemptResult;
            invokeConnectionStateMachineListener(new ConnectionStateEvent.TransitionFailed(initialState, successorState,
                            transitionFailureResult));
            return transitionAttemptResult;
        }

        // If transitionAttemptResult is not an instance of TransitionFailureResult, then it has to be of type
        // TransitionSuccessResult.
        StateTransitionResult.Success transitionSuccessResult = (StateTransitionResult.Success) transitionAttemptResult;

        currentStateVertex = successorStateVertex;
        invokeConnectionStateMachineListener(
                        new ConnectionStateEvent.SuccessfullyTransitionedInto(successorState, transitionSuccessResult));

        return transitionSuccessResult;
    }

    @Override
    protected void sendInternal(TopLevelStreamElement element) throws NotConnectedException, InterruptedException {
        final XmppClientToServerTransport transport = activeTransport;
        if (transport != null) {
            if (offerToHooksIfStreamIsNotEstablished(element)) {
                return;
            }
            throwIfSendingNotAllowed(element);
            if (addToStreamTransitionElements(element)) {
                transport.notifyAboutNewOutgoingElements();
                return;
            }

            // Note that this returns false, and does not throw, if the queue is shut down while we are waiting for
            // free space in it. Hence an InterruptedException always means that this thread was interrupted.
            boolean enqueued = outgoingElementsQueue.putIfNotShutdown(element);
            if (enqueued) {
                transport.notifyAboutNewOutgoingElements();
                return;
            }
        }

        offerWhileDisconnectedOrThrow(element);
    }

    @Override
    protected void sendNonBlockingInternal(TopLevelStreamElement element) throws NotConnectedException, OutgoingQueueFullException {
        final XmppClientToServerTransport transport = activeTransport;
        if (transport != null) {
            if (offerToHooksIfStreamIsNotEstablished(element)) {
                return;
            }
            throwIfSendingNotAllowed(element);
            if (addToStreamTransitionElements(element)) {
                transport.notifyAboutNewOutgoingElements();
                return;
            }

            boolean enqueued = outgoingElementsQueue.offer(element);
            if (enqueued) {
                transport.notifyAboutNewOutgoingElements();
                return;
            }

            if (!outgoingElementsQueue.isShutdown()) {
                throw new OutgoingQueueFullException();
            }
        }

        offerWhileDisconnectedOrThrow(element);
    }

    /**
     * Add an element to the elements of the current stream transition, if there is one, and if the element is sent by the
     * thread which performs it.
     *
     * @param element the element which was sent.
     * @return <code>true</code> if the element was added.
     */
    private boolean addToStreamTransitionElements(TopLevelStreamElement element) {
        if (!streamTransitionInProgress || !Thread.currentThread().equals(streamEstablishingThread)) {
            return false;
        }

        synchronized (outgoingElementsHandoverLock) {
            if (!streamTransitionInProgress || outgoingElementsQueue.isShutdown()) {
                // The connection is, or is about to be, shut down.
                return false;
            }
            streamTransitionElements.add(element);
            return true;
        }
    }

    /**
     * Check if a stream transition holds back all elements which are not part of it. This is no longer the case once the
     * stream is about to be closed, as the closing stream element would be held back too.
     *
     * @return <code>true</code> if the elements are held back.
     */
    private boolean isOutputHeldBackByStreamTransition() {
        return streamTransitionInProgress && !outgoingQueueHoldIgnored;
    }

    private void resetStreamTransition() {
        assert Thread.holdsLock(outgoingElementsHandoverLock);

        streamTransitionInProgress = false;
        streamTransitionElements.clear();
    }

    /**
     * Throw if TLS is required, but not established yet, and the element is not part of the TLS negotiation. Note that
     * this must be checked after the element was offered to the hooks, as they may withhold it until the stream is
     * established.
     *
     * @param element the element which was sent.
     * @throws NotConnectedException if the element must not be sent yet.
     */
    private void throwIfSendingNotAllowed(TopLevelStreamElement element) throws NotConnectedException {
        if (!isSendingAllowed(element)) {
            throw new NotConnectedException(this, "TLS is required, but not established yet");
        }
    }

    /**
     * Offer a stanza which is sent while the stream of this connection is not established yet, that is, while no
     * resource is bound, to the outgoing element hooks. If the stanza would be put into the outgoing queue, then it
     * would be sent via a stream which is potentially not even authenticated, and hence it would be lost. A hook which
     * accepts elements while the connection is disconnected, like stream management if there is a resumable stream,
     * takes care of such a stanza instead.
     * <p>
     * If no hook is responsible for the stanza, then this method returns <code>false</code> and the stanza is sent as
     * usual. This is, for example, required for stanzas which are deliberately sent prior the authentication, like the
     * ones of in-band registration. Note that such a stanza is handed to a hook as well, if one is responsible, as the
     * connection can not tell which stream a stanza is meant for. The stanzas of the thread which establishes the
     * stream, like the request to bind a resource, are never offered to the hooks.
     * </p>
     *
     * @param element the element which was sent.
     * @return <code>true</code> if a hook accepted the element.
     * @throws NotConnectedException if a hook is responsible for the element, but was not able to accept it.
     */
    private boolean offerToHooksIfStreamIsNotEstablished(TopLevelStreamElement element) throws NotConnectedException {
        if (resourceBound || !(element instanceof Stanza)) {
            return false;
        }

        if (Thread.currentThread().equals(streamEstablishingThread)) {
            return false;
        }

        for (OutgoingElementHook outgoingElementHook : outgoingElementHooks) {
            if (outgoingElementHook.offerWhileDisconnected(element)) {
                return true;
            }
        }

        // No hook accepted the stanza. If there is nevertheless a hook which accepts elements, then it is responsible
        // for the stanza, but was not able to accept it, for example because it reached its capacity. The sender is
        // notified, just like if the stanza would have been sent while the connection is disconnected.
        for (OutgoingElementHook outgoingElementHook : outgoingElementHooks) {
            if (outgoingElementHook.acceptsElementsWhileDisconnected()) {
                throw new NotConnectedException();
            }
        }

        return false;
    }

    /**
     * Offer an element, which can not be sent because the connection is not connected or about to be disconnected, to
     * the outgoing element hooks.
     *
     * @param element the element which was sent.
     * @throws NotConnectedException if no hook accepted the element.
     */
    private void offerWhileDisconnectedOrThrow(TopLevelStreamElement element) throws NotConnectedException {
        for (OutgoingElementHook outgoingElementHook : outgoingElementHooks) {
            if (outgoingElementHook.offerWhileDisconnected(element)) {
                return;
            }
        }

        throw new NotConnectedException();
    }

    @Override
    protected void throwNotConnectedExceptionIfAppropriate() throws NotConnectedException {
        if (isConnected()) {
            return;
        }

        // A connection module, for example stream management if the stream is resumable, may accept elements even
        // though the connection is not connected.
        for (OutgoingElementHook outgoingElementHook : outgoingElementHooks) {
            if (outgoingElementHook.acceptsElementsWhileDisconnected()) {
                return;
            }
        }

        throw new NotConnectedException();
    }

    private boolean isOutgoingQueueOnHold() {
        if (outgoingQueueHoldIgnored) {
            // The stream is about to be closed, send what is left.
            return false;
        }

        for (OutgoingElementHook outgoingElementHook : outgoingElementHooks) {
            if (outgoingElementHook.isOutgoingQueueOnHold()) {
                return true;
            }
        }

        return false;
    }

    private boolean hasPendingOutgoingElements() {
        try {
            synchronized (outgoingElementsHandoverLock) {
                if (closingStreamElementHandedOver) {
                    return false;
                }

                if (!streamTransitionElements.isEmpty()) {
                    return true;
                }

                if (isOutputHeldBackByStreamTransition()) {
                    return false;
                }

                for (OutgoingElementHook outgoingElementHook : outgoingElementHooks) {
                    if (outgoingElementHook.hasPriorityElement()) {
                        return true;
                    }
                }

                if (outgoingElementsQueue.isEmpty()) {
                    return pendingClosingStreamElement != null;
                }

                return !isOutgoingQueueOnHold();
            }
        } catch (RuntimeException | Error e) {
            handleThrowableOfOutgoingElementHook(e);
            return false;
        }
    }

    private TopLevelStreamElement pollNextOutgoingElement() {
        try {
            synchronized (outgoingElementsHandoverLock) {
                if (closingStreamElementHandedOver) {
                    return null;
                }

                TopLevelStreamElement element = streamTransitionElements.poll();
                if (element == null) {
                    if (isOutputHeldBackByStreamTransition()) {
                        return null;
                    }

                    for (OutgoingElementHook outgoingElementHook : outgoingElementHooks) {
                        element = outgoingElementHook.pollPriorityElement();
                        if (element != null) {
                            break;
                        }
                    }
                }

                if (element == null) {
                    if (outgoingElementsQueue.isEmpty()) {
                        // Everything was sent, so the stream can be closed, if this is requested.
                        element = pendingClosingStreamElement;
                        pendingClosingStreamElement = null;
                        closingStreamElementHandedOver = element != null;
                    } else if (!isOutgoingQueueOnHold()) {
                        // Note that we only ask the hooks if the queue is on hold if there is actually an element
                        // which would be withheld.
                        element = outgoingElementsQueue.poll();
                    }

                    if (element == null) {
                        return null;
                    }
                }

                for (OutgoingElementHook outgoingElementHook : outgoingElementHooks) {
                    outgoingElementHook.onElementHandedToTransport(element);
                }

                return element;
            }
        } catch (RuntimeException | Error e) {
            handleThrowableOfOutgoingElementHook(e);
            return null;
        }
    }

    /**
     * Handle a runtime exception or an error thrown by an outgoing element hook. The hooks are invoked by the thread
     * of the transport which writes, which is typically a thread shared by multiple connections. Hence neither must
     * propagate: the thread would not finish what it does for this connection, for example request the interest ops
     * of the channel again, or it would even terminate. Both are reported as connection error instead. Note that
     * this method must not be invoked while the outgoing elements handover lock is held.
     *
     * @param throwable the runtime exception or the error.
     */
    private void handleThrowableOfOutgoingElementHook(Throwable throwable) {
        if (throwable instanceof Exception) {
            LOGGER.log(Level.WARNING, "Runtime exception while handling the outgoing elements of " + this, throwable);
            notifyConnectionError((Exception) throwable);
            return;
        }

        // A connection error has to be an exception, hence the error is wrapped.
        LOGGER.log(Level.SEVERE, "Error while handling the outgoing elements of " + this, throwable);
        notifyConnectionError(new IllegalStateException(
                        "Handling the outgoing elements of " + this + " failed with " + throwable, throwable));
    }

    @Override
    public synchronized void disconnect(Presence unavailablePresence) throws NotConnectedException {
        final XmppClientToServerTransport transport = activeTransport;
        if (unavailablePresence != null && transport != null) {
            // The unavailable presence is put into the outgoing queue, behind the elements which are already in it.
            // If an outgoing element hook holds the queue, then those elements are not sent, and if the queue is
            // also full, then sending the presence blocks, while we hold the monitor of the connection. As the
            // stream is about to be closed anyway, the hold is ignored from now on, and not only from the moment on
            // the stream is closed. Note that the transport has to be notified, as it does not retrieve elements
            // from a queue which is on hold.
            outgoingQueueHoldIgnored = true;
            transport.notifyAboutNewOutgoingElements();
        }
        try {
            super.disconnect(unavailablePresence);
        } catch (NotConnectedException e) {
            if (unavailablePresence == null || !isConnected() || !connectionLostAfterStreamClosed) {
                throw e;
            }
            // The unavailable presence can not be sent, as the transport lost the connection after the server closed
            // its stream, which shut the outgoing queue down. Otherwise the connection would stay connected, until
            // the thread which onStreamClosed() started disconnects it. Hence disconnect it without the presence.
            super.disconnect(null);
            throw e;
        } finally {
            // This was already reset if the connection got shut down. But not if sending the unavailable presence
            // failed, in which case the connection is still connected and the hold applies again.
            outgoingQueueHoldIgnored = false;
        }
    }

    @Override
    protected void shutdown() {
        shutdown(false, null);
    }

    @Override
    public void instantShutdown() {
        instantShutdown(null);
    }

    @Override
    protected void instantShutdown(Exception connectionError) {
        // Shut down the outgoing elements queue before the connection is locked. This wakes up the threads which
        // wait for free space in the queue, one of which may hold the lock of the connection.
        outgoingElementsQueue.shutdown();

        synchronized (this) {
            shutdown(true, connectionError);
        }
    }

    @Override
    public ModularXmppClientToServerConnectionConfiguration getConfiguration() {
        return configuration;
    }

    private void shutdown(boolean instant, Exception cause) {
        Class<? extends StateDescriptor> mandatoryIntermediateState;
        if (instant) {
            mandatoryIntermediateState = InstantShutdownStateDescriptor.class;
        } else {
            mandatoryIntermediateState = ShutdownStateDescriptor.class;
        }

        // If the connection is already disconnected, then the walk below will not do anything.
        final boolean wasDisconnected = isCurrentStateDisconnected();

        WalkStateGraphContext context = buildNewWalkTo(
                        DisconnectedStateDescriptor.class).withMandatoryIntermediateState(
                                        mandatoryIntermediateState).build();

        try {
            walkStateGraph(context);
        } catch (IOException | SmackException | InterruptedException | XMPPException e) {
            throw new IllegalStateException("A walk to disconnected state should never throw", e);
        } finally {
            afterShutdown(instant, cause, wasDisconnected);
        }
    }

    private boolean isCurrentStateDisconnected() {
        return currentStateVertex.getElement().getStateDescriptor().getClass() == DisconnectedStateDescriptor.class;
    }

    /**
     * Shut down and drain the outgoing elements queue, and notify the connection shutdown hooks. The queue must be
     * empty when the connection is disconnected, as otherwise the elements left in it would be sent, ahead of the
     * stream open, once the connection is connected again.
     * <p>
     * If the connection was already disconnected, then the hooks are only notified if an orderly shutdown was
     * requested, see {@link ConnectionShutdownHook#disconnectRequestedWhileDisconnected()}.
     * </p>
     *
     * @param instant if the connection was instantly shut down.
     * @param cause the exception which caused the shutdown, or <code>null</code>.
     * @param wasDisconnected if the connection was already disconnected prior this shutdown.
     */
    private void afterShutdown(boolean instant, Exception cause, boolean wasDisconnected) {
        synchronized (outgoingElementsHandoverLock) {
            // Note that the queue is usually already shut down at this point, as an orderly shutdown shuts it down
            // when it makes the closing stream element available, and an instant shutdown does it right at its
            // beginning.
            outgoingElementsQueue.shutdown();

            List<TopLevelStreamElement> unsentElements = new ArrayList<>(outgoingElementsQueue.size());
            outgoingElementsQueue.drainTo(unsentElements);

            resetStreamTransition();
            outgoingQueueHoldIgnored = false;
            pendingClosingStreamElement = null;
            closingStreamElementHandedOver = false;

            if (wasDisconnected) {
                if (!instant) {
                    // The user requested to disconnect a connection which is not connected. Note that an orderly
                    // shutdown is only performed on behalf of the user: the connection itself only disconnects, in
                    // response to the server closing the stream, while it is connected.
                    for (ConnectionShutdownHook connectionShutdownHook : connectionShutdownHooks) {
                        try {
                            connectionShutdownHook.disconnectRequestedWhileDisconnected();
                        } catch (RuntimeException e) {
                            LOGGER.log(Level.WARNING, "Connection shutdown hook threw", e);
                        }
                    }
                }
                return;
            }

            unsentElements = Collections.unmodifiableList(unsentElements);
            for (ConnectionShutdownHook connectionShutdownHook : connectionShutdownHooks) {
                try {
                    connectionShutdownHook.afterDisconnect(instant, cause, unsentElements);
                } catch (RuntimeException e) {
                    LOGGER.log(Level.WARNING, "Connection shutdown hook threw", e);
                }
            }
        }
    }

    private SSLSession getSSLSession() {
        final XmppClientToServerTransport transport = activeTransport;
        if (transport == null) {
            return null;
        }
        return transport.getSslSession();
    }

    @Override
    protected byte[] exportTlsKeyingMaterial(String label, byte[] context, int length) {
        final XmppClientToServerTransport transport = activeTransport;
        if (transport == null) {
            return null;
        }
        return transport.exportTlsKeyingMaterial(label, context, length);
    }

    @Override
    protected void afterFeaturesReceived() {
        featuresReceived = true;
        notifyWaitingThreads();
    }

    private void parseAndProcessElement(String element) {
        try {
            XmlPullParser parser = PacketParserUtils.getParserFor(element);

            // Skip the enclosing stream open what is guaranteed to be there.
            parser.next();

            XmlPullParser.Event event = parser.getEventType();
            outerloop: while (true) {
                switch (event) {
                case START_ELEMENT:
                    throwIfProcessingNotAllowed(parser);

                    final String name = parser.getName();
                    // Note that we don't handle "stream" here as it's done in the splitter.
                    switch (name) {
                    case Message.ELEMENT:
                    case IQ.IQ_ELEMENT:
                    case Presence.ELEMENT:
                        try {
                            parseAndProcessStanza(parser);
                        } finally {
                            for (IncomingStanzaHook incomingStanzaHook : incomingStanzaHooks) {
                                incomingStanzaHook.onIncomingStanzaProcessed();
                            }
                        }
                        break;
                    case "error":
                        StreamError streamError = PacketParserUtils.parseStreamError(parser, null, getJxmppContext());
                        StreamErrorException streamErrorException = new StreamErrorException(streamError);
                        setCurrentConnectionExceptionAndNotify(streamErrorException);
                        throw streamErrorException;
                    case "features":
                        parseFeatures(parser);
                        afterFeaturesReceived();
                        break;
                    default:
                        parseAndProcessNonza(parser);
                        break;
                    }
                    break;
                case END_DOCUMENT:
                    break outerloop;
                default: // fall out
                }
                event = parser.next();
            }
        } catch (XmlPullParserException | IOException | InterruptedException | StreamErrorException
                        | SmackParsingException e) {
            notifyConnectionError(e);
        } catch (SecurityRequiredByClientException e) {
            if (activeTransport == null) {
                // The connection was shut down while elements which were received earlier are still being processed.
                LOGGER.log(Level.FINE, "Ignoring element received by " + this + " as it was shut down", e);
                return;
            }
            notifyConnectionError(e);
        } catch (RuntimeException e) {
            // This method is invoked by the thread which reads from the transport, which is typically a thread shared
            // by multiple connections, like a reactor thread. Hence a runtime exception, for example thrown by a
            // provider, must not propagate. It would terminate the thread and leave this connection in limbo.
            LOGGER.log(Level.WARNING, "Runtime exception while processing an incoming element of " + this, e);
            notifyConnectionError(e);
        } catch (Error e) {
            // The same applies to an error, for example a StackOverflowError caused by a deeply nested element, or an
            // AssertionError. A connection error has to be an exception, hence the error is wrapped.
            LOGGER.log(Level.SEVERE, "Error while processing an incoming element of " + this, e);
            notifyConnectionError(new IllegalStateException(
                            "Processing an incoming element of " + this + " failed with " + e, e));
        }
    }

    private void onStreamClosed() {
        if (!outgoingElementsQueue.isShutdown()) {
            try {
                throwIfStreamClosedBeforeTls();
            } catch (SecurityRequiredByClientException e) {
                notifyConnectionError(e);
                return;
            }
        }

        closingStreamReceived = true;
        notifyWaitingThreads();

        if (outgoingElementsQueue.isShutdown()) {
            // We initiated the termination of the stream, and this is the server's closing stream element.
            return;
        }

        // We received a closing stream element from the server without us sending a closing stream element first.
        // This means that the server wants to terminate the stream, therefore disconnect the connection. Note that
        // this method is invoked by the thread which reads from the transport, hence the disconnect has to be
        // performed by another thread.
        asyncGo(() -> {
            // The connection may get disconnected, and even connected again, before this is performed. Hence decide
            // while holding the monitor of the connection, which is held while the connection gets connected or
            // disconnected, and only disconnect if the server closed the stream which is established right now.
            synchronized (this) {
                if (!isConnected() || !closingStreamReceived) {
                    return;
                }
                LOGGER.info(this + " received closing </stream> element. Server wants to terminate the connection, calling disconnect()");
                disconnect();
            }
        });
    }

    /**
     * Wait until our closing stream element was sent, or until it is known that it can not be sent any more.
     *
     * @return <code>true</code> if our closing stream element was sent.
     */
    private boolean waitForClosingStreamElementSent() {
        try {
            waitForConditionOrThrowConnectionException(() -> closingStreamSent || connectionLostAfterStreamClosed,
                            "closing stream element to be sent");
        } catch (InterruptedException | SmackException.SmackWrappedException | NoResponseException e) {
            LOGGER.log(Level.INFO, "Exception while waiting for the closing stream element to be sent " + this, e);
            return false;
        }
        return closingStreamSent;
    }

    private synchronized void prepareToWaitForFeaturesReceived() {
        featuresReceived = false;
    }

    private void waitForFeaturesReceived(String waitFor) throws InterruptedException, SmackException, XMPPException {
        waitForConditionOrThrowConnectionException(() -> featuresReceived, waitFor);
    }

    @Override
    protected AbstractStreamOpen getStreamOpen(DomainBareJid to, CharSequence from, String id, String lang) {
        StreamOpenAndCloseFactory streamOpenAndCloseFactory = activeTransport.getStreamOpenAndCloseFactory();
        return streamOpenAndCloseFactory.createStreamOpen(to, from, id, lang);
    }

    private void newStreamOpenWaitForFeaturesSequence(String waitFor)
                    throws InterruptedException, SmackException, XMPPException {
        prepareToWaitForFeaturesReceived();

        // Create StreamOpen from StreamOpenAndCloseFactory via underlying transport.
        StreamOpenAndCloseFactory streamOpenAndCloseFactory = activeTransport.getStreamOpenAndCloseFactory();
        CharSequence from = null;
        CharSequence localpart = connectionInternal.connection.getConfiguration().getUsername();
        DomainBareJid xmppServiceDomain = getXMPPServiceDomain();
        if (localpart != null) {
            from = XmppStringUtils.completeJidFrom(localpart, xmppServiceDomain);
        }
        AbstractStreamOpen streamOpen = streamOpenAndCloseFactory.createStreamOpen(xmppServiceDomain, from,
                        getStreamId(), getConfiguration().getXmlLang());
        sendStreamOpen(streamOpen);

        waitForFeaturesReceived(waitFor);
    }

    private void sendStreamOpen(AbstractStreamOpen streamOpen) throws NotConnectedException, InterruptedException {
        sendNonza(streamOpen);
        updateOutgoingStreamXmlEnvironmentOnStreamOpen(streamOpen);
    }

    @SuppressWarnings("this-escape")
    public static class DisconnectedStateDescriptor extends StateDescriptor {
        protected DisconnectedStateDescriptor() {
            super(DisconnectedState.class, StateDescriptor.Property.finalState);
            addSuccessor(LookupRemoteConnectionEndpointsStateDescriptor.class);
        }
    }

    private void clearInputOutputFilters() {
        synchronized (this) {
            if (inputOutputFilters.isEmpty()) {
                previousInputOutputFilters = null;
            } else {
                // Set the previous filters before the current ones are cleared, as getFilterStats() reads them in the
                // opposite order.
                previousInputOutputFilters = new ArrayList<>(inputOutputFilters);
                inputOutputFilters.clear();
            }
        }
    }

    private final class DisconnectedState extends State {
        // Invoked via reflection.
        @SuppressWarnings("UnusedMethod")
        private DisconnectedState(StateDescriptor stateDescriptor,
                        ModularXmppClientToServerConnectionInternal connectionInternal) {
            super(stateDescriptor, connectionInternal);
        }

        @Override
        public StateTransitionResult.AttemptResult transitionInto(WalkStateGraphContext walkStateGraphContext) {
            clearInputOutputFilters();

            // Reset all states we have visited when transitioning from disconnected to authenticated. This assumes that
            // every state after authenticated does not need to be reset.
            ListIterator<State> it = walkFromDisconnectToAuthenticated.listIterator(
                            walkFromDisconnectToAuthenticated.size());
            while (it.hasPrevious()) {
                State stateToReset = it.previous();
                try {
                    stateToReset.resetState();
                } catch (RuntimeException e) {
                    // The connection is already closed. Hence the walk must not be unwound, and the remaining states have
                    // to be reset too, otherwise it would not be possible to use the connection again.
                    LOGGER.log(Level.WARNING, "Could not reset " + stateToReset, e);
                }
            }
            walkFromDisconnectToAuthenticated = null;

            return StateTransitionResult.Success.EMPTY_INSTANCE;
        }
    }

    public static final class LookupRemoteConnectionEndpointsStateDescriptor extends StateDescriptor {
        private LookupRemoteConnectionEndpointsStateDescriptor() {
            super(LookupRemoteConnectionEndpointsState.class);
        }
    }

    private final class LookupRemoteConnectionEndpointsState extends State {
        // Invoked via reflection.
        @SuppressWarnings("UnusedMethod")
        private LookupRemoteConnectionEndpointsState(StateDescriptor stateDescriptor,
                        ModularXmppClientToServerConnectionInternal connectionInternal) {
            super(stateDescriptor, connectionInternal);
        }

        @Override
        public AttemptResult transitionInto(WalkStateGraphContext walkStateGraphContext) throws XMPPErrorException,
                        SASLErrorException, IOException, SmackException, InterruptedException, FailedNonzaException {
            // There is a challenge here: We are going to trigger the discovery of endpoints which will run
            // asynchronously. After a timeout, all discovered endpoints are collected. To prevent stale results from
            // previous discover runs, the results are communicated via SmackFuture, so that we always handle the most
            // up-to-date results.

            Map<XmppClientToServerTransport, List<SmackFuture<LookupConnectionEndpointsResult, Exception>>> lookupFutures = new HashMap<>(
                            transports.size());

            final int numberOfFutures;
            {
                List<SmackFuture<?, ?>> allFutures = new ArrayList<>();
                for (XmppClientToServerTransport transport : transports.values()) {
                    // First we clear the transport of any potentially previously discovered connection endpoints.
                    transport.resetDiscoveredConnectionEndpoints();

                    // Ask the transport to start the discovery of remote connection endpoints asynchronously.
                    List<SmackFuture<LookupConnectionEndpointsResult, Exception>> transportFutures = transport.lookupConnectionEndpoints();

                    lookupFutures.put(transport, transportFutures);
                    allFutures.addAll(transportFutures);
                }

                numberOfFutures = allFutures.size();

                // Wait until all features are ready or if the timeout occurs. Note that we do not inspect and react the
                // return value of SmackFuture.await() as we want to collect the LookupConnectionEndpointsFailed later.
                SmackFuture.await(allFutures, getReplyTimeout(), TimeUnit.MILLISECONDS);
            }

            // Note that we do not pass the lookupFailures in case there is at least one successful transport. The
            // lookup failures are also recording in LookupConnectionEndpointsSuccess, e.g. as part of
            // RemoteXmppTcpConnectionEndpoints.Result.
            List<LookupConnectionEndpointsFailed> lookupFailures = new ArrayList<>(numberOfFutures);

            boolean atLeastOneConnectionEndpointDiscovered = false;
            for (Map.Entry<XmppClientToServerTransport, List<SmackFuture<LookupConnectionEndpointsResult, Exception>>> entry : lookupFutures.entrySet()) {
                XmppClientToServerTransport transport = entry.getKey();

                for (SmackFuture<LookupConnectionEndpointsResult, Exception> future : entry.getValue()) {
                    LookupConnectionEndpointsResult result = future.getIfAvailable();

                    if (result == null) {
                        continue;
                    }

                    if (result instanceof LookupConnectionEndpointsFailed) {
                        LookupConnectionEndpointsFailed lookupFailure = (LookupConnectionEndpointsFailed) result;
                        lookupFailures.add(lookupFailure);
                        continue;
                    }

                    LookupConnectionEndpointsSuccess successResult = (LookupConnectionEndpointsSuccess) result;

                    // Arm the transport with the success result, so that its information can be used by the transport
                    // to establish the connection.
                    transport.loadConnectionEndpoints(successResult);

                    // Mark that the connection attempt can continue.
                    atLeastOneConnectionEndpointDiscovered = true;
                }
            }

            if (!atLeastOneConnectionEndpointDiscovered) {
                throw SmackException.NoEndpointsDiscoveredException.from(lookupFailures);
            }

            if (!lookupFailures.isEmpty()) {
                // TODO: Put those non-fatal lookup failures into a sink of the connection so that the user is able to
                // be aware of them.
            }

            // Even though the outgoing elements queue is unrelated to the lookup remote connection endpoints state, we
            // do start the queue at this point. The transports will need it available. The queue is shut down, and
            // drained, when the connection is shut down or if the attempt to connect fails.
            outgoingElementsQueue.start();

            return StateTransitionResult.Success.EMPTY_INSTANCE;
        }

        @Override
        public void resetState() {
            for (XmppClientToServerTransport transport : transports.values()) {
                transport.resetDiscoveredConnectionEndpoints();
            }
        }
    }

    public static final class ConnectedButUnauthenticatedStateDescriptor extends StateDescriptor {
        private ConnectedButUnauthenticatedStateDescriptor() {
            super(ConnectedButUnauthenticatedState.class, StateDescriptor.Property.finalState);
            addSuccessor(SaslAuthenticationStateDescriptor.class);
            addSuccessor(InstantShutdownStateDescriptor.class);
            addSuccessor(ShutdownStateDescriptor.class);
        }
    }

    private final class ConnectedButUnauthenticatedState extends State {
        // Invoked via reflection.
        @SuppressWarnings("UnusedMethod")
        private ConnectedButUnauthenticatedState(StateDescriptor stateDescriptor,
                        ModularXmppClientToServerConnectionInternal connectionInternal) {
            super(stateDescriptor, connectionInternal);
        }

        @Override
        public StateTransitionResult.AttemptResult transitionInto(WalkStateGraphContext walkStateGraphContext) {
            assert walkFromDisconnectToAuthenticated == null;

            if (walkStateGraphContext.isWalksFinalState(getStateDescriptor())) {
                // If this is the final state, then record the walk so far.
                walkFromDisconnectToAuthenticated = walkStateGraphContext.getWalk();
            }

            // This is a new stream, hence there is no resource bound (yet).
            resourceBound = false;
            connected = true;
            return StateTransitionResult.Success.EMPTY_INSTANCE;
        }

        @Override
        public void resetState() {
            connected = false;
        }
    }

    public static final class SaslAuthenticationStateDescriptor extends StateDescriptor {
        private SaslAuthenticationStateDescriptor() {
            super(SaslAuthenticationState.class, "RFC 6120 § 6");
            addSuccessor(AuthenticatedButUnboundStateDescriptor.class);
        }
    }

    private final class SaslAuthenticationState extends State {
        // Invoked via reflection.
        @SuppressWarnings("UnusedMethod")
        private SaslAuthenticationState(StateDescriptor stateDescriptor,
                        ModularXmppClientToServerConnectionInternal connectionInternal) {
            super(stateDescriptor, connectionInternal);
        }

        @Override
        public StateTransitionResult.AttemptResult transitionInto(WalkStateGraphContext walkStateGraphContext)
                        throws IOException, SmackException, InterruptedException, XMPPException {
            prepareToWaitForFeaturesReceived();

            LoginContext loginContext = walkStateGraphContext.getLoginContext();
            SASLMechanism usedSaslMechanism = authenticate(loginContext.username, loginContext.password,
                            config.getAuthzid(), getSSLSession());
            // authenticate() will only return if the SASL authentication was successful, but we also need to wait for
            // the next round of stream features.

            // From now on the server considers the stream as authenticated. If the walk fails later on, for example
            // because the server does not respond in time to the request to bind a resource, then the stream can not
            // be used for another attempt to log in.
            walkStateGraphContext.requestInstantShutdownIfWalkFails();

            waitForFeaturesReceived("server stream features after SASL authentication");

            return new SaslAuthenticationSuccessResult(usedSaslMechanism);
        }
    }

    public static final class SaslAuthenticationSuccessResult extends StateTransitionResult.Success {
        private final String saslMechanismName;

        private SaslAuthenticationSuccessResult(SASLMechanism usedSaslMechanism) {
            super("SASL authentication successfull using " + usedSaslMechanism.getName());
            this.saslMechanismName = usedSaslMechanism.getName();
        }

        public String getSaslMechanismName() {
            return saslMechanismName;
        }
    }

    public static final class AuthenticatedButUnboundStateDescriptor extends StateDescriptor {
        private AuthenticatedButUnboundStateDescriptor() {
            super(AuthenticatedButUnboundState.class, StateDescriptor.Property.multiVisitState);
            addSuccessor(ResourceBindingStateDescriptor.class);
        }
    }

    @SuppressWarnings("ClassCanBeStatic")
    private final class AuthenticatedButUnboundState extends State {
        // Invoked via reflection.
        @SuppressWarnings("UnusedMethod")
        private AuthenticatedButUnboundState(StateDescriptor stateDescriptor,
                        ModularXmppClientToServerConnectionInternal connectionInternal) {
            super(stateDescriptor, connectionInternal);
        }

        @Override
        public StateTransitionResult.TransitionImpossible isTransitionToPossible(WalkStateGraphContext walkStateGraphContext) {
            if (resourceBound) {
                return new StateTransitionResult.TransitionImpossibleReason("Resource is already bound");
            }
            return null;
        }

        @Override
        public StateTransitionResult.Success transitionInto(WalkStateGraphContext walkStateGraphContext) {
            return StateTransitionResult.Success.EMPTY_INSTANCE;
        }
    }

    public static final class ResourceBindingStateDescriptor extends StateDescriptor {
        // Invoked via reflection.
        @SuppressWarnings("UnusedMethod")
        private ResourceBindingStateDescriptor() {
            super(ResourceBindingState.class, "RFC 6120 § 7");
            addSuccessor(AuthenticatedAndResourceBoundStateDescriptor.class);
        }
    }

    private final class ResourceBindingState extends State {
        // Invoked via reflection.
        @SuppressWarnings("UnusedMethod")
        private ResourceBindingState(StateDescriptor stateDescriptor,
                        ModularXmppClientToServerConnectionInternal connectionInternal) {
            super(stateDescriptor, connectionInternal);
        }

        @Override
        public StateTransitionResult.AttemptResult transitionInto(WalkStateGraphContext walkStateGraphContext)
                        throws IOException, SmackException, InterruptedException, XMPPException {
            // Calling bindResourceAndEstablishSession() below requires the lastFeaturesReceived sync point to be
            // signaled.
            // Since we entered this state, the FSM has decided that the last features have been received, hence signal
            // the sync point.
            lastFeaturesReceived = true;
            notifyWaitingThreads();

            LoginContext loginContext = walkStateGraphContext.getLoginContext();
            Resourcepart resource = bindResourceAndEstablishSession(loginContext.resource);
            resourceBound = true;

            return new ResourceBoundResult(resource, loginContext.resource);
        }
    }

    public static final class ResourceBoundResult extends StateTransitionResult.Success {
        private final Resourcepart resource;

        private ResourceBoundResult(Resourcepart boundResource, Resourcepart requestedResource) {
            super("Resource '" + boundResource + "' bound (requested: '" + requestedResource + "')");
            this.resource = boundResource;
        }

        public Resourcepart getResource() {
            return resource;
        }
    }

    private boolean compressionEnabled;

    @Override
    public boolean isUsingCompression() {
        return compressionEnabled;
    }

    public static final class AuthenticatedAndResourceBoundStateDescriptor extends StateDescriptor {
        private AuthenticatedAndResourceBoundStateDescriptor() {
            super(AuthenticatedAndResourceBoundState.class, StateDescriptor.Property.finalState);
            addSuccessor(InstantShutdownStateDescriptor.class);
            addSuccessor(ShutdownStateDescriptor.class);
        }
    }

    private final class AuthenticatedAndResourceBoundState extends State {
        // Invoked via reflection.
        @SuppressWarnings("UnusedMethod")
        private AuthenticatedAndResourceBoundState(StateDescriptor stateDescriptor,
                        ModularXmppClientToServerConnectionInternal connectionInternal) {
            super(stateDescriptor, connectionInternal);
        }

        @Override
        public StateTransitionResult.TransitionImpossible isTransitionToPossible(WalkStateGraphContext walkStateGraphContext) {
            if (!resourceBound) {
                return new StateTransitionResult.TransitionImpossibleReason("Resource not bound");
            }
            return null;
        }

        @Override
        public StateTransitionResult.AttemptResult transitionInto(WalkStateGraphContext walkStateGraphContext)
                        throws NotConnectedException, InterruptedException {
            if (walkFromDisconnectToAuthenticated != null) {
                // If there was already a previous walk to ConnectedButUnauthenticated, then the context of the current
                // walk must not start from the 'Disconnected' state.
                assert walkStateGraphContext.getWalk().get(
                                0).getStateDescriptor().getClass() != DisconnectedStateDescriptor.class;
                // Append the current walk to the previous one.
                walkStateGraphContext.appendWalkTo(walkFromDisconnectToAuthenticated);
            } else {
                walkFromDisconnectToAuthenticated = new ArrayList<>(walkStateGraphContext.getWalkLength() + 1);
                walkStateGraphContext.appendWalkTo(walkFromDisconnectToAuthenticated);
            }
            walkFromDisconnectToAuthenticated.add(this);

            afterSuccessfulLogin(walkStateGraphContext.isStreamResumed());

            return StateTransitionResult.Success.EMPTY_INSTANCE;
        }

        @Override
        public void resetState() {
            authenticated = false;
        }
    }

    static final class ShutdownStateDescriptor extends StateDescriptor {
        private ShutdownStateDescriptor() {
            super(ShutdownState.class);
            addSuccessor(CloseConnectionStateDescriptor.class);
        }
    }

    private final class ShutdownState extends State {
        // Invoked via reflection.
        @SuppressWarnings("UnusedMethod")
        private ShutdownState(StateDescriptor stateDescriptor,
                        ModularXmppClientToServerConnectionInternal connectionInternal) {
            super(stateDescriptor, connectionInternal);
        }

        @Override
        public StateTransitionResult.TransitionImpossible isTransitionToPossible(
                        WalkStateGraphContext walkStateGraphContext) {
            ensureNotOnOurWayToAuthenticatedAndResourceBound(walkStateGraphContext);
            return null;
        }

        @Override
        public StateTransitionResult.AttemptResult transitionInto(WalkStateGraphContext walkStateGraphContext) {
            // Note that we do not reset closingStreamReceived here. It is reset when the connection is established and
            // it may already be set if it was the server who initiated the termination of the stream.

            closingStreamSent = false;

            for (ConnectionShutdownHook connectionShutdownHook : connectionShutdownHooks) {
                try {
                    connectionShutdownHook.beforeStreamClose();
                } catch (RuntimeException e) {
                    // A hook which throws must not abort the shutdown, as the connection would stay connected.
                    LOGGER.log(Level.WARNING, "Connection shutdown hook threw", e);
                }
            }

            // From now on, the elements in the outgoing queue are sent even if the queue is on hold.
            outgoingQueueHoldIgnored = true;

            StreamOpenAndCloseFactory openAndCloseFactory = activeTransport.getStreamOpenAndCloseFactory();
            AbstractStreamClose closeStreamElement = openAndCloseFactory.createStreamClose();

            // No further elements are accepted from now on. The closing stream element is not put into the outgoing
            // queue, as the queue may be full. Instead it is sent once the elements which are left in the queue have
            // been sent. Both, shutting down the queue and making the closing stream element available, happens
            // while the handover lock is held. A thread which retrieves the next outgoing element therefore either
            // does not see the closing stream element yet, or it sees a queue which no longer grows. Otherwise such
            // a thread could hand out the closing stream element ahead of an element which was accepted before the
            // queue got shut down. And it could clear the closing stream element right after it was set here, in
            // which case the element would never be sent.
            synchronized (outgoingElementsHandoverLock) {
                outgoingElementsQueue.shutdown();
                pendingClosingStreamElement = closeStreamElement;
            }
            activeTransport.notifyAboutNewOutgoingElements();

            // First wait until our closing stream element was sent. Usually this is implied by the reception of the
            // server's closing stream element. But not if it was the server who initiated the termination of the
            // stream, in which case we already received its closing stream element and would otherwise close the
            // connection before our closing stream element was sent. There is nothing to wait for if the transport
            // lost the connection after the server closed its stream. Waiting would even fail in this case, if the
            // connection exception was set, see onConnectionLostAfterStreamClosed(IOException).
            boolean closingStreamSent = !connectionLostAfterStreamClosed && waitForClosingStreamElementSent();

            boolean successfullyReceivedStreamClose;
            if (closingStreamSent) {
                successfullyReceivedStreamClose = waitForClosingStreamTagFromServer();
            } else {
                // If our closing stream element could not be sent, then there is no point in waiting for the one of
                // the server. And if the connection was lost, then the filters can not be closed orderly any more.
                successfullyReceivedStreamClose = closingStreamReceived && !connectionLostAfterStreamClosed;
            }

            if (successfullyReceivedStreamClose) {
                for (Iterator<XmppInputOutputFilter> it = connectionInternal.getXmppInputOutputFilterBeginIterator(); it.hasNext();) {
                    XmppInputOutputFilter filter = it.next();
                    filter.closeInputOutput();
                }

                // Closing the filters may produced new outgoing data. Notify the transport about it.
                activeTransport.afterFiltersClosed();

                for (Iterator<XmppInputOutputFilter> it = connectionInternal.getXmppInputOutputFilterBeginIterator(); it.hasNext();) {
                    XmppInputOutputFilter filter = it.next();
                    try {
                        filter.waitUntilInputOutputClosed();
                    } catch (IOException | CertificateException | InterruptedException | SmackException | XMPPException  e) {
                        LOGGER.log(Level.WARNING, "waitUntilInputOutputClosed() threw", e);
                    }
                }

                // For correctness we set authenticated to false here, even though we will later again set it to
                // false in the disconnected state.
                authenticated = false;
            }

            return StateTransitionResult.Success.EMPTY_INSTANCE;
        }
    }

    static final class InstantShutdownStateDescriptor extends StateDescriptor {
        private InstantShutdownStateDescriptor() {
            super(InstantShutdownState.class);
            addSuccessor(CloseConnectionStateDescriptor.class);
        }
    }

    private static final class InstantShutdownState extends NoOpState {
        // Invoked via reflection.
        @SuppressWarnings("UnusedMethod")
        private InstantShutdownState(ModularXmppClientToServerConnection connection, StateDescriptor stateDescriptor,
                        ModularXmppClientToServerConnectionInternal connectionInternal) {
            super(connection, stateDescriptor, connectionInternal);
        }

        @Override
        public StateTransitionResult.TransitionImpossible isTransitionToPossible(
                        WalkStateGraphContext walkStateGraphContext) {
            ensureNotOnOurWayToAuthenticatedAndResourceBound(walkStateGraphContext);
            return null;
        }
    }

    private static final class CloseConnectionStateDescriptor extends StateDescriptor {
        private CloseConnectionStateDescriptor() {
            super(CloseConnectionState.class);
            addSuccessor(DisconnectedStateDescriptor.class);
        }
    }

    private final class CloseConnectionState extends State {
        // Invoked via reflection.
        @SuppressWarnings("UnusedMethod")
        private CloseConnectionState(StateDescriptor stateDescriptor,
                        ModularXmppClientToServerConnectionInternal connectionInternal) {
            super(stateDescriptor, connectionInternal);
        }

        @Override
        public StateTransitionResult.AttemptResult transitionInto(WalkStateGraphContext walkStateGraphContext) {
            activeTransport.disconnect();
            activeTransport = null;

            authenticated = connected = false;
            resourceBound = false;

            return StateTransitionResult.Success.EMPTY_INSTANCE;
        }
    }

    public void addConnectionStateMachineListener(ConnectionStateMachineListener connectionStateMachineListener) {
        connectionStateMachineListeners.add(connectionStateMachineListener);
    }

    public boolean removeConnectionStateMachineListener(ConnectionStateMachineListener connectionStateMachineListener) {
        return connectionStateMachineListeners.remove(connectionStateMachineListener);
    }

    private void invokeConnectionStateMachineListener(ConnectionStateEvent connectionStateEvent) {
        if (connectionStateMachineListeners.isEmpty()) {
            return;
        }

        ASYNC_BUT_ORDERED.performAsyncButOrdered(this, () -> {
            for (ConnectionStateMachineListener connectionStateMachineListener : connectionStateMachineListeners) {
                connectionStateMachineListener.onConnectionStateEvent(connectionStateEvent, this);
            }
        });
    }

    @Override
    public boolean isSecureConnection() {
        final XmppClientToServerTransport transport = activeTransport;
        if (transport == null) {
            return false;
        }
        return transport.isTransportSecured();
    }

    @Override
    protected boolean isPreviousConnectionStillProcessed() {
        // Every transport is asked, as there is no active transport while the connection is not connected.
        for (XmppClientToServerTransport transport : transports.values()) {
            if (transport.isStillProcessingPreviousConnection()) {
                return true;
            }
        }
        return false;
    }

    @Override
    protected void connectInternal() throws SmackException, IOException, XMPPException, InterruptedException {
        WalkStateGraphContext walkStateGraphContext = buildNewWalkTo(
                        ConnectedButUnauthenticatedStateDescriptor.class).build();
        streamEstablishingThread = Thread.currentThread();
        try {
            walkStateGraph(walkStateGraphContext);
        } catch (IOException | SmackException | InterruptedException | XMPPException | RuntimeException e) {
            if (isCurrentStateDisconnected()) {
                afterFailedWalkFromDisconnected();
            }
            throw e;
        } finally {
            streamEstablishingThread = null;
        }
    }

    /**
     * Clean up after a walk which started in the disconnected state failed. The states which were entered by the walk
     * have been reset at this point, and the connection is again in the disconnected state. However, this state was
     * not reached by a walk over the states which close the connection. Hence we have to perform what those states
     * do, so that the connection is in the same condition as after a regular shutdown.
     */
    private void afterFailedWalkFromDisconnected() {
        final XmppClientToServerTransport transport = activeTransport;
        if (transport != null) {
            // The transport may already have been disconnected when its states were reset.
            transport.disconnect();
            activeTransport = null;
        }

        authenticated = connected = false;
        resourceBound = false;

        clearInputOutputFilters();

        // The elements which were put into the queue but have not been sent, for example the stream open, must not
        // stay in the queue. But another thread may have sent elements while we tried to connect, which the sender
        // considers as sent. Hence offer them to the outgoing element hooks, like elements which are sent while the
        // connection is disconnected.
        synchronized (outgoingElementsHandoverLock) {
            outgoingElementsQueue.shutdown();
            resetStreamTransition();

            List<TopLevelStreamElement> unsentElements = new ArrayList<>(outgoingElementsQueue.size());
            outgoingElementsQueue.drainTo(unsentElements);
            for (TopLevelStreamElement unsentElement : unsentElements) {
                for (OutgoingElementHook outgoingElementHook : outgoingElementHooks) {
                    boolean accepted;
                    try {
                        accepted = outgoingElementHook.offerWhileDisconnected(unsentElement);
                    } catch (RuntimeException e) {
                        // A hook which throws must not replace the exception which let the attempt to connect fail,
                        // and it must not keep the remaining elements from being offered.
                        LOGGER.log(Level.WARNING, "Outgoing element hook " + outgoingElementHook.getClass().getName()
                                        + " threw when it was offered an unsent element of " + this, e);
                        accepted = false;
                    }
                    if (accepted) {
                        break;
                    }
                }
            }
        }
    }

    @Override
    public InetAddress getLocalAddress() {
        return null;
    }

    private Map<String, Object> getFilterStats() {
        // Do not acquire the monitor of this connection here, as it is held while the connection is, for example,
        // connecting. Instead, take a snapshot of the current filters first, and only then read the previous ones. If
        // the filters are cleared concurrently, then we either see them in the snapshot or as previous filters.
        Collection<XmppInputOutputFilter> filters = new ArrayList<>(inputOutputFilters);
        if (filters.isEmpty()) {
            final Collection<XmppInputOutputFilter> previousFilters = previousInputOutputFilters;
            if (previousFilters != null) {
                filters = previousFilters;
            }
        }

        Map<String, Object> filterStats = new HashMap<>(filters.size());
        for (XmppInputOutputFilter xmppInputOutputFilter : filters) {
            Object stats = xmppInputOutputFilter.getStats();
            String filterName = xmppInputOutputFilter.getFilterName();

            filterStats.put(filterName, stats);
        }

        return filterStats;
    }

    /**
     * Get the statistics of this connection.
     * <p>
     * This method does not block, even if another thread currently connects, authenticates or disconnects this
     * connection. The returned statistics are a snapshot which is not taken atomically. Hence the individual values may
     * be slightly inconsistent with each other if the connection is in use.
     * </p>
     *
     * @return the statistics of this connection.
     */
    public Stats getStats() {
        Map<Class<? extends ModularXmppClientToServerConnectionModuleDescriptor>, XmppClientToServerTransport.Stats> transportsStats = new HashMap<>(
                        transports.size());
        for (Map.Entry<Class<? extends ModularXmppClientToServerConnectionModuleDescriptor>, XmppClientToServerTransport> entry : transports.entrySet()) {
            XmppClientToServerTransport.Stats transportStats = entry.getValue().getStats();

            transportsStats.put(entry.getKey(), transportStats);
        }

        Map<String, Object> filterStats = getFilterStats();

        return new Stats(transportsStats, filterStats);
    }

    public static final class Stats extends AbstractStats {
        public final Map<Class<? extends ModularXmppClientToServerConnectionModuleDescriptor>, XmppClientToServerTransport.Stats> transportsStats;
        public final Map<String, Object> filtersStats;

        private Stats(Map<Class<? extends ModularXmppClientToServerConnectionModuleDescriptor>, XmppClientToServerTransport.Stats> transportsStats,
                        Map<String, Object> filtersStats) {
            this.transportsStats = Collections.unmodifiableMap(transportsStats);
            this.filtersStats = Collections.unmodifiableMap(filtersStats);
        }

        @Override
        public void appendStatsTo(ExtendedAppendable appendable) throws IOException {
            StringUtils.appendHeading(appendable, "Connection stats", '#').append('\n');

            for (Map.Entry<Class<? extends ModularXmppClientToServerConnectionModuleDescriptor>, XmppClientToServerTransport.Stats> entry : transportsStats.entrySet()) {
                Class<? extends ModularXmppClientToServerConnectionModuleDescriptor> transportClass = entry.getKey();
                XmppClientToServerTransport.Stats stats = entry.getValue();

                StringUtils.appendHeading(appendable, transportClass.getName());
                if (stats != null) {
                    appendable.append(stats.toString());
                } else {
                    appendable.append("No stats available.");
                }
                appendable.append('\n');
            }

            for (Map.Entry<String, Object> entry : filtersStats.entrySet()) {
                String filterName = entry.getKey();
                Object filterStats = entry.getValue();

                StringUtils.appendHeading(appendable, filterName);
                appendable.append(filterStats.toString()).append('\n');
            }
        }

    }
}
