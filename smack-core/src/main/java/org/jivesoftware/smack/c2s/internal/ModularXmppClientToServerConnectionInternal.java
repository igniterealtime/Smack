/*
 *
 * Copyright 2020-2026 Florian Schmaus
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
package org.jivesoftware.smack.c2s.internal;

import java.io.IOException;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.SelectableChannel;
import java.nio.channels.SelectionKey;
import java.util.Collection;
import java.util.ListIterator;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

import javax.net.ssl.SSLSession;

import org.jivesoftware.smack.NonzaCallback.NonzaListener;
import org.jivesoftware.smack.ScheduledAction;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.SmackException.NoResponseException;
import org.jivesoftware.smack.SmackException.NotConnectedException;
import org.jivesoftware.smack.SmackException.SmackWrappedException;
import org.jivesoftware.smack.SmackReactor;
import org.jivesoftware.smack.SmackReactor.ChannelSelectedCallback;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.XMPPException.FailedNonzaException;
import org.jivesoftware.smack.XmppInputOutputFilter;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.XmppClientToServerTransport;
import org.jivesoftware.smack.debugger.SmackDebugger;
import org.jivesoftware.smack.fsm.ConnectionStateEvent;
import org.jivesoftware.smack.internal.SmackTlsContext;
import org.jivesoftware.smack.packet.Nonza;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.sasl.SASLMechanism;
import org.jivesoftware.smack.util.PacketParserUtils;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jxmpp.jid.EntityFullJid;

public abstract class ModularXmppClientToServerConnectionInternal {

    private final SmackReactor reactor;

    public final ModularXmppClientToServerConnection connection;

    public final SmackDebugger smackDebugger;

    protected ModularXmppClientToServerConnectionInternal(ModularXmppClientToServerConnection connection, SmackReactor reactor,
                    SmackDebugger smackDebugger) {
        this.connection = connection;
        this.reactor = reactor;
        this.smackDebugger = smackDebugger;
    }

    public SelectionKey registerWithSelector(SelectableChannel channel, int ops, ChannelSelectedCallback callback)
                    throws ClosedChannelException {
        return reactor.registerWithSelector(channel, ops, callback);
    }

    public void setInterestOps(SelectionKey selectionKey, int interestOps) {
        reactor.setInterestOps(selectionKey, interestOps);
    }

    public final void withSmackDebugger(Consumer<SmackDebugger> smackDebuggerConsumer) {
        if (smackDebugger == null) {
            return;
        }

        smackDebuggerConsumer.accept(smackDebugger);
    }

    public abstract XmlEnvironment getOutgoingStreamXmlEnvironment();

    // TODO: The incomingElement parameter was previously of type TopLevelStreamElement, but I believe it has to be
    // of type string. But would this also work for BOSH or WebSocket?
    public abstract void parseAndProcessElement(String wrappedCompleteIncomingElement);

    public abstract void notifyConnectionError(Exception e);

    public final String onStreamOpen(String streamOpen) {
        XmlPullParser streamOpenParser;
        try {
            streamOpenParser = PacketParserUtils.getParserFor(streamOpen);
        } catch (XmlPullParserException | IOException e) {
            // Should never happen.
            throw new AssertionError(e);
        }
        String streamClose = onStreamOpen(streamOpenParser);
        return streamClose;
    }

    public abstract String onStreamOpen(XmlPullParser parser);

    /**
     * Invoked by the transport if the server closed its stream. This refers to the connection which the transport
     * announced by its most recent invocation of {@link #setTransport(XmppClientToServerTransport)}, see there.
     */
    public abstract void onStreamClosed();

    /**
     * Invoked by the transport if it lost the connection to the server after the server closed its stream. This is not
     * a connection error, as the server is free to close the connection once it closed its stream. However, the
     * transport is no longer able to send elements, including our closing stream element. Hence the connection shuts
     * its outgoing queue down. And if it was the server which started to close the stream, then the given exception
     * becomes the current connection exception, so that threads which wait for the server fail, without the connection
     * listeners being notified: the connection gets disconnected in response to the server closing its stream.
     * <p>
     * This refers to the connection which the transport announced by its most recent invocation of
     * {@link #setTransport(XmppClientToServerTransport)}, see there.
     * </p>
     *
     * @param e the I/O exception which revealed that the connection was lost.
     */
    public abstract void onConnectionLostAfterStreamClosed(IOException e);

    public abstract void fireFirstLevelElementSendListeners(TopLevelStreamElement element);

    public abstract void invokeConnectionStateMachineListener(ConnectionStateEvent connectionStateEvent);

    public abstract void addXmppInputOutputFilter(XmppInputOutputFilter xmppInputOutputFilter);

    public abstract ListIterator<XmppInputOutputFilter> getXmppInputOutputFilterBeginIterator();

    public abstract ListIterator<XmppInputOutputFilter> getXmppInputOutputFilterEndIterator();

    /**
     * Check if the active transport hands the data it sends and receives to the filters which were added via
     * {@link #addXmppInputOutputFilter(XmppInputOutputFilter)}.
     *
     * @return <code>true</code> if there is an active transport and it uses the filters.
     */
    public abstract boolean areXmppInputOutputFiltersSupported();

    /**
     * Begin a stream transition, which is the negotiation of something that changes how the bytes of the stream are
     * processed, like stream compression. This has to be invoked by the thread which establishes the stream, before it
     * sends the request, and is followed by {@link #endStreamTransition()} once the stream is usable again. In between
     * <ul>
     * <li>only the elements which are sent by the thread that establishes the stream are handed to the transport, as
     * everything else could end up on the wrong side of the transition. This includes the priority elements of the
     * {@link OutgoingElementHook}s. Those elements are held back until the transition ended.</li>
     * <li>a filter that is added by a listener for the response, see {@link #addNonzaListener(Class, NonzaListener)}, is
     * already used for the data which immediately follows the response, see {@link #isStreamTransitionInProgress()}.</li>
     * </ul>
     * This is not limited to a single request with its response: everything the thread sends until the end of the
     * transition belongs to it, for example a whole SASL2 authentication, or a stream open.
     * <p>
     * If establishing the stream fails during the transition, then the transition must not be ended, as the state of the
     * stream is unknown. It ends when the connection is shut down, and what was held back is treated like everything else
     * that could not be sent.
     * </p>
     */
    public abstract void beginStreamTransition();

    /**
     * End a stream transition, see {@link #beginStreamTransition()}.
     */
    public abstract void endStreamTransition();

    /**
     * Check if a stream transition is in progress, see {@link #beginStreamTransition()}. If this is the case, then a
     * transport which supports filters has to check after every element it received if a filter was added, and has to
     * hand the remaining data it already read to the added filter first.
     *
     * @return <code>true</code> if a stream transition is in progress.
     */
    public abstract boolean isStreamTransitionInProgress();

    public abstract void prepareToWaitForFeaturesReceived();

    public abstract void waitForFeaturesReceived(String waitFor) throws InterruptedException, SmackException, XMPPException;

    public abstract void newStreamOpenWaitForFeaturesSequence(String waitFor) throws InterruptedException,
                    NoResponseException, NotConnectedException, SmackException, XMPPException;

    public abstract SmackTlsContext getSmackTlsContext();

    public abstract SSLSession getSslSession();

    public abstract <SN extends Nonza, FN extends Nonza> SN sendAndWaitForResponse(Nonza nonza,
                    Class<SN> successNonzaClass, Class<FN> failedNonzaClass)
                    throws NoResponseException, NotConnectedException, FailedNonzaException, InterruptedException;

    public abstract <SN extends Nonza, FN extends Nonza> SN sendAndWaitForResponse(Nonza nonza,
                    Collection<Class<? extends SN>> successNonzaClasses, Class<FN> failedNonzaClass)
                    throws NoResponseException, NotConnectedException, FailedNonzaException, InterruptedException;

    /**
     * Set the user's full JID as result of a resource binding performed by the server, e.g. via Bind 2 (XEP-0386).
     * This also marks the resource as bound for the current stream.
     *
     * @param boundUser the full JID bound by the server.
     */
    public abstract void setBoundUser(EntityFullJid boundUser);

    /**
     * Set the SASL mechanism with which the connection was authenticated. This has to be called right after the
     * authentication succeeded.
     *
     * @param mechanism the SASL mechanism.
     */
    public abstract void setUsedSaslMechanism(SASLMechanism mechanism);

    public abstract void asyncGo(Runnable runnable);

    public abstract void waitForConditionOrThrowConnectionException(Supplier<Boolean> condition, String waitFor)
                    throws InterruptedException, SmackWrappedException, NoResponseException;

    public abstract void notifyWaitingThreads();

    public abstract void setCompressionEnabled(boolean compressionEnabled);

    /**
     * Set the active transport (TCP, BOSH, WebSocket, …) to be used for the XMPP connection. Also marks the connection
     * as connected.
     * <p>
     * What a transport reports via {@link #onStreamClosed()} and {@link #onConnectionLostAfterStreamClosed(IOException)}
     * refers to the connection which was announced by the most recent invocation of this method. Reports which were
     * made before are discarded by this method. Note that the outgoing queue is not started again, though: if a
     * transport reports the loss of a previous connection once the connection is being connected again, then the
     * attempt to connect fails. Hence a transport must not report something for a previous connection after it invoked
     * this method for a new one.
     * </p>
     *
     * @param xmppTransport the active transport.
     */
    public abstract void setTransport(XmppClientToServerTransport xmppTransport);

    public abstract void notifyDataReceived();

    /**
     * Check if there are outgoing top-level stream elements which the transport should send.
     * <p>
     * A result of <code>true</code> is only a hint: {@link #pollNextOutgoingElement()} may nevertheless return
     * <code>null</code>, for example because an {@link OutgoingElementHook} put the outgoing queue on hold, or because
     * the connection got shut down in between. Hence a transport must not rely on getting an element after this
     * method returned <code>true</code>. If this method returned <code>false</code>, then the transport is notified
     * once there are outgoing elements.
     * </p>
     *
     * @return <code>true</code> if there are currently outgoing elements.
     */
    public abstract boolean hasPendingOutgoingElements();

    /**
     * Retrieve the next outgoing top-level stream element the transport should send. This is either a priority
     * element of an {@link OutgoingElementHook} or the next element of the connection's outgoing queue. Transports
     * must retrieve the elements exclusively via this method, and they must send the elements in the order in which
     * this method returned them.
     * <p>
     * This method may return <code>null</code> at any time, even right after {@link #hasPendingOutgoingElements()}
     * returned <code>true</code>, and even if the outgoing queue of the connection is not empty. Transports have to
     * retrieve elements until this method returns <code>null</code>, as elements which become available while an
     * element is retrieved are not necessarily announced. After this method returned <code>null</code>, the transport
     * is notified once there are outgoing elements again.
     * </p>
     *
     * @return the next element to send or <code>null</code> if there is currently none.
     */
    public abstract TopLevelStreamElement pollNextOutgoingElement();

    /**
     * Notify the active transport, if there is one, that there are new outgoing elements. Connection modules have to
     * invoke this after an {@link OutgoingElementHook} got a new priority element, or after it no longer holds the
     * outgoing queue.
     */
    public abstract void notifyAboutNewOutgoingElements();

    /**
     * Add a hook which is invoked for every incoming stanza.
     *
     * @param incomingStanzaHook the hook to add.
     */
    public abstract void addIncomingStanzaHook(IncomingStanzaHook incomingStanzaHook);

    /**
     * Add a hook into the flow of the outgoing top-level stream elements.
     *
     * @param outgoingElementHook the hook to add.
     */
    public abstract void addOutgoingElementHook(OutgoingElementHook outgoingElementHook);

    /**
     * Add a hook which is invoked when the connection is shut down.
     *
     * @param connectionShutdownHook the hook to add.
     */
    public abstract void addConnectionShutdownHook(ConnectionShutdownHook connectionShutdownHook);

    /**
     * Add a listener which is invoked for every received nonza of the given class. Unlike the listeners used by
     * {@link #sendAndWaitForResponse(Nonza, Class, Class)}, this listener stays installed.
     * <p>
     * The listener is invoked by the thread which reads from the transport, in the order the elements were received,
     * and before the next element of the stream is processed. The listener must not block.
     * </p>
     *
     * @param <N> the type of the nonza.
     * @param nonzaClass the class of the nonza.
     * @param nonzaListener the listener to add.
     */
    public abstract <N extends Nonza> void addNonzaListener(Class<N> nonzaClass, NonzaListener<N> nonzaListener);

    /**
     * Schedule the given runnable to be run after the given delay. The runnable must not block.
     *
     * @param runnable the runnable to schedule.
     * @param delay the delay.
     * @param unit the time unit of the delay.
     * @return the scheduled action, which can be used to cancel it.
     */
    public abstract ScheduledAction schedule(Runnable runnable, long delay, TimeUnit unit);

    /**
     * Check if a resource was bound on the current stream.
     *
     * @return <code>true</code> if a resource was bound on the current stream.
     */
    public abstract boolean isResourceBound();

    /**
     * Check if a module may restart the stream after the resource was bound, but before the login is finished. It depends
     * on the server if what was negotiated together with the resource binding, besides the resource itself, is still in
     * effect after that. Hence such things should only be negotiated once the login reached the state which comes after the
     * potential restart.
     * <p>
     * This can be used before the features which the server offers after the authentication are known. Therefore a result of
     * <code>true</code> does not mean that the stream is going to be restarted.
     * </p>
     *
     * @return <code>true</code> if a module may restart the stream after the resource was bound.
     */
    public abstract boolean mayRestartStreamAfterResourceBinding();

}
