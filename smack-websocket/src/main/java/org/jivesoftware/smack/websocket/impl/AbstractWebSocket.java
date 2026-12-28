/*
 *
 * Copyright 2020 Aditya Borikar, 2020-2023 Florian Schmaus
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
package org.jivesoftware.smack.websocket.impl;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.net.ssl.SSLSession;
import javax.xml.namespace.QName;

import org.jivesoftware.smack.SmackFuture;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.internal.ModularXmppClientToServerConnectionInternal;
import org.jivesoftware.smack.debugger.SmackDebugger;
import org.jivesoftware.smack.internal.SmackTlsContext;
import org.jivesoftware.smack.packet.AbstractStreamClose;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.util.PacketParserUtils;
import org.jivesoftware.smack.websocket.WebSocketException;
import org.jivesoftware.smack.websocket.elements.WebSocketCloseElement;
import org.jivesoftware.smack.websocket.elements.WebSocketOpenElement;
import org.jivesoftware.smack.websocket.rce.WebSocketRemoteConnectionEndpoint;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

public abstract class AbstractWebSocket {

    protected static final Logger LOGGER = Logger.getLogger(AbstractWebSocket.class.getName());

    protected static final String SEC_WEBSOCKET_PROTOCOL_HEADER_FILED_NAME = "Sec-WebSocket-Protocol";
    protected static final String SEC_WEBSOCKET_PROTOCOL_HEADER_FILED_VALUE_XMPP = "xmpp";

    protected final SmackFuture.InternalSmackFuture<AbstractWebSocket, Exception> future = new SmackFuture.InternalSmackFuture<>();

    /**
     * The internal connection interface. This field is private, as implementations of this class can be provided by
     * the user, which must not be able to reach the internal connection interface.
     */
    private final ModularXmppClientToServerConnectionInternal connectionInternal;

    protected final WebSocketRemoteConnectionEndpoint endpoint;

    private final SmackWebSocketDebugger debugger;

    protected AbstractWebSocket(WebSocketRemoteConnectionEndpoint endpoint,
                    WebSocketConnectionHandle connectionHandle) {
        this.endpoint = endpoint;
        this.connectionInternal = connectionHandle.getConnectionInternal();

        final SmackDebugger smackDebugger = connectionInternal.smackDebugger;
        if (smackDebugger != null) {
            debugger = new SmackWebSocketDebugger(smackDebugger);
        } else {
            debugger = null;
        }
    }

    public final WebSocketRemoteConnectionEndpoint getEndpoint() {
        return endpoint;
    }

    /**
     * Get the connection this WebSocket belongs to.
     *
     * @return the connection of this WebSocket.
     */
    protected final ModularXmppClientToServerConnection getConnection() {
        return connectionInternal.connection;
    }

    /**
     * Get the TLS context to use when establishing a secure WebSocket.
     *
     * @return the TLS context or <code>null</code>.
     */
    protected final SmackTlsContext getSmackTlsContext() {
        return connectionInternal.getSmackTlsContext();
    }

    private String streamOpen;
    private String streamClose;

    /**
     * Whether we received the closing stream element of the server.
     */
    private volatile boolean incomingStreamClosed;

    /**
     * Whether we sent, or are about to send, our closing stream element.
     */
    private volatile boolean outgoingStreamClosed;

    /**
     * Why this WebSocket ended, or <code>null</code> if this was not reported yet.
     */
    private volatile Throwable endCause;

    /**
     * Set once this WebSocket got disconnected, see {@link #onWebSocketDisconnected()}.
     */
    private volatile boolean disconnected;

    /**
     * The threads which are currently reporting to the connection that this WebSocket ended.
     */
    private final Set<Thread> reportingThreads = ConcurrentHashMap.newKeySet();

    protected final void onIncomingWebSocketElement(String element) {
        if (debugger != null) {
            debugger.incoming(element);
        }

        // TODO: Once smack-websocket-java15 is there, we have to re-evaluate if the async operation here is still
        // required, or if it should only be performed if OkHTTP is used.
        if (isOpenElement(element)) {
            // Transform the XMPP WebSocket <open/> element to a RFC 6120 <stream> open tag.
            streamOpen = getStreamFromOpenElement(element);
            streamClose = connectionInternal.onStreamOpen(streamOpen);
            return;
        }

        if (isCloseElement(element)) {
            incomingStreamClosed = true;
            connectionInternal.onStreamClosed();
            return;
        }

        connectionInternal.withSmackDebugger(debugger -> debugger.onIncomingElementCompleted());

        // TODO: Do we need to wrap the element again in the stream open to get the
        // correct XML scoping (just like the modular TCP connection does)? It appears
        // that this not really required, as onStreamOpen() will set the incomingStreamEnvironment, which is used for
        // parsing.
        String wrappedCompleteElement = streamOpen + element + streamClose;
        connectionInternal.parseAndProcessElement(wrappedCompleteElement);
    }

    static String getStreamFromOpenElement(String openElement) {
        String streamElement = openElement.replaceFirst("\\A<open ", "<stream:stream ")
                                          .replace("urn:ietf:params:xml:ns:xmpp-framing", "jabber:client")
                                          .replaceFirst("/>\\s*\\z", " xmlns:stream='http://etherx.jabber.org/streams'>")
                                          .replaceFirst("></open>\\s*\\z", " xmlns:stream='http://etherx.jabber.org/streams'>");

        return streamElement;
    }

    static boolean isOpenElement(String text) {
        XmlPullParser parser;
        try {
            parser = PacketParserUtils.getParserFor(text);
            QName qname = parser.getQName();
            return qname.equals(WebSocketOpenElement.QNAME);
        } catch (XmlPullParserException | IOException e) {
            LOGGER.log(Level.WARNING, "Could not inspect \"" + text + "\" for open element", e);
            return false;
        }
    }

    static boolean isCloseElement(String text) {
        XmlPullParser parser;
        try {
            parser = PacketParserUtils.getParserFor(text);
            QName qname = parser.getQName();
            return qname.equals(WebSocketCloseElement.QNAME);
        } catch (XmlPullParserException | IOException e) {
            LOGGER.log(Level.WARNING, "Could not inspect \"" + text + "\" for close element", e);
            return false;
        }
    }

    protected void onWebSocketFailure(Throwable throwable) {
        WebSocketException websocketException = new WebSocketException(throwable);

        // If we are already connected, then we need to notify the connection that it got tear down. Otherwise we
        // need to notify the thread calling connect() that the connection failed.
        if (future.wasSuccessful()) {
            connectionInternal.notifyConnectionError(websocketException);
        } else {
            future.setException(websocketException);
        }
    }

    /**
     * Invoked by the implementation once the WebSocket is established. This has no effect if the WebSocket already
     * ended, as the server may close it right after the opening handshake.
     */
    protected final void onWebSocketEstablished() {
        synchronized (future) {
            if (!future.isDone()) {
                future.setResult(this);
            }
        }
    }

    /**
     * Invoked by the implementation if the server closed the WebSocket. See {@link #onWebSocketEnded(Throwable)}.
     *
     * @param statusCode the status code sent by the server.
     * @param reason the reason sent by the server, which may be empty.
     */
    protected final void onWebSocketClosed(int statusCode, String reason) {
        String message = "The server closed the WebSocket with status code " + statusCode;
        if (!reason.isEmpty()) {
            message += ": " + reason;
        }
        onWebSocketEnded(new IOException(message));
    }

    /**
     * Invoked by the implementation if the WebSocket can no longer be used, either because the server closed it, or
     * because of a failure. If the WebSocket was not established yet, then the attempt to connect fails. Otherwise this
     * is a connection error, unless one side already closed its XMPP stream. Only the first invocation has an effect.
     * <p>
     * Implementations which use this method have to invoke {@link #onWebSocketDisconnected()} when they get disconnected.
     * </p>
     *
     * @param cause why the WebSocket ended.
     */
    protected final void onWebSocketEnded(Throwable cause) {
        synchronized (future) {
            if (endCause != null) {
                return;
            }
            endCause = cause;

            if (!future.wasSuccessful()) {
                future.setException(new WebSocketException(cause));
                return;
            }
        }

        reportEnd(cause);
    }

    private void reportEnd(Throwable cause) {
        final Thread currentThread = Thread.currentThread();
        // Must be added before 'disconnected' is checked. Hence either nothing is reported, or whoever checks
        // isReportingWebSocketEnd() after this WebSocket got disconnected knows that this thread may still do so.
        final boolean added = reportingThreads.add(currentThread);
        try {
            if (disconnected) {
                LOGGER.log(Level.FINER, "Not reporting the end of " + this + " as it got disconnected", cause);
                return;
            }

            final boolean incomingStreamClosed = this.incomingStreamClosed;
            if (!incomingStreamClosed && !outgoingStreamClosed) {
                connectionInternal.notifyConnectionError(new WebSocketException(cause));
                return;
            }

            // The server is free to close the WebSocket once it closed its stream, or once we closed ours. This is not
            // an error, but wakes up those who wait for something to be sent or received.
            IOException ioException = cause instanceof IOException ? (IOException) cause : new IOException(cause);
            connectionInternal.onConnectionLostAfterStreamClosed(ioException);
            if (!incomingStreamClosed) {
                // RFC 7395 § 3.6: If the WebSocket is closed without the stream having been closed first, then the
                // stream is considered implicitly closed. Hence do not wait for the closing stream element of the
                // server.
                connectionInternal.onStreamClosed();
            }
        } finally {
            if (added) {
                reportingThreads.remove(currentThread);
            }
        }
    }

    /**
     * Mark this WebSocket as disconnected. From now on, its end is no longer reported to the connection, which may
     * already use a new WebSocket. Implementations have to invoke this first when they get disconnected.
     */
    protected final void onWebSocketDisconnected() {
        disconnected = true;
    }

    /**
     * Check if this WebSocket got disconnected.
     *
     * @return <code>true</code> if {@link #onWebSocketDisconnected()} was invoked.
     */
    protected final boolean isWebSocketDisconnected() {
        return disconnected;
    }

    /**
     * Check if another thread is still reporting to the connection that this WebSocket ended. This may be the case even
     * after this WebSocket got disconnected, but only for a report which started before. The connection must not use a
     * new WebSocket as long as this returns <code>true</code>, as the report would be attributed to the new one.
     *
     * @return <code>true</code> if a thread, other than the current one, is reporting the end of this WebSocket.
     */
    public final boolean isReportingWebSocketEnd() {
        final Thread currentThread = Thread.currentThread();
        for (Thread reportingThread : reportingThreads) {
            if (!reportingThread.equals(currentThread)) {
                return true;
            }
        }
        return false;
    }

    public final SmackFuture<AbstractWebSocket, Exception> getFuture() {
        return future;
    }

    public final void send(TopLevelStreamElement element) {
        if (element instanceof AbstractStreamClose) {
            // Must be set before it is checked below if the WebSocket ended, as reportEnd() reads it.
            outgoingStreamClosed = true;
        }

        final Throwable endCause = this.endCause;
        if (endCause != null) {
            // The WebSocket may have ended right after it was established, before the connection started to use it. In
            // this case, the connection ignored what we reported. Hence report it again.
            reportEnd(endCause);
            return;
        }

        XmlEnvironment outgoingStreamXmlEnvironment = connectionInternal.getOutgoingStreamXmlEnvironment();
        String elementString = element.toXML(outgoingStreamXmlEnvironment).toString();

        // TODO: We could make use of Java 11's WebSocket (is)last feature when sending
        if (debugger != null) {
            debugger.outgoing(elementString);
        }

        send(elementString);
    }

    protected abstract void send(String element);

    /**
     * Disconnect this WebSocket. Afterwards, it must not start to report anything to the connection any more.
     * <p>
     * This is also invoked if this WebSocket is not connected yet, for example because the server did not answer in
     * time. In this case, the WebSocket must be closed if it gets connected later.
     * </p>
     *
     * @param code the WebSocket status code to send to the server.
     * @param message the reason to send to the server.
     */
    public abstract void disconnect(int code, String message);

    public boolean isConnectionSecure() {
        return endpoint.isSecureEndpoint();
    }

    public abstract SSLSession getSSLSession();

    @Override
    public final String toString() {
        return getClass().getSimpleName() + "[" + connectionInternal.connection + "]";
    }
}
