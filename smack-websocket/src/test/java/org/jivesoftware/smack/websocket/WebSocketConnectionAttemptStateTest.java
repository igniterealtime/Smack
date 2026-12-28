/*
 *
  * Copyright 2020 Aditya Borikar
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
package org.jivesoftware.smack.websocket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.withSettings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import org.jivesoftware.smack.ConnectionConfiguration.SecurityMode;
import org.jivesoftware.smack.SmackException.NoResponseException;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.c2s.internal.ModularXmppClientToServerConnectionInternal;
import org.jivesoftware.smack.fsm.StateTransitionResult;
import org.jivesoftware.smack.websocket.impl.AbstractWebSocket;
import org.jivesoftware.smack.websocket.impl.WebSocketFactory;
import org.jivesoftware.smack.websocket.rce.InsecureWebSocketRemoteConnectionEndpoint;
import org.jivesoftware.smack.websocket.rce.SecureWebSocketRemoteConnectionEndpoint;
import org.jivesoftware.smack.websocket.rce.WebSocketRemoteConnectionEndpointLookup;

import org.junit.jupiter.api.Test;
import org.jxmpp.stringprep.XmppStringprepException;

public class WebSocketConnectionAttemptStateTest {

    private static final SecureWebSocketRemoteConnectionEndpoint SECURE_ENDPOINT = SecureWebSocketRemoteConnectionEndpoint.from(
                    "wss://example.org:5443/ws");
    private static final InsecureWebSocketRemoteConnectionEndpoint INSECURE_ENDPOINT = InsecureWebSocketRemoteConnectionEndpoint.from(
                    "ws://example.org:5280/ws");

    private static final long REPLY_TIMEOUT = 200;

    /**
     * The WebSockets that were created, in this order.
     */
    private final List<TestWebSocket> webSockets = new ArrayList<>();

    @Test
    public void constructorTest() {
        assertThrows(AssertionError.class, () -> new WebSocketConnectionAttemptState(null, null, null));
    }

    @Test
    public void insecureEndpointIsNotTriedIfSecurityIsRequired() throws InterruptedException, XmppStringprepException {
        WebSocketConnectionAttemptState attemptState = createAttemptState(SecurityMode.required, true, true,
                        TestWebSocket::failed);

        StateTransitionResult.Failure failure = attemptState.establishWebSocketConnection();

        assertEquals(List.of(SECURE_ENDPOINT), getTriedEndpoints());
        assertEquals("Can not connect to wss://example.org:5443/ws", failure.toString());
        assertNull(attemptState.getConnectedWebSocket());
    }

    @Test
    public void failureIsReportedIfOnlyInsecureEndpointsWereFoundButSecurityIsRequired()
                    throws InterruptedException, XmppStringprepException {
        WebSocketConnectionAttemptState attemptState = createAttemptState(SecurityMode.required, false, true,
                        TestWebSocket::connected);

        StateTransitionResult.Failure failure = attemptState.establishWebSocketConnection();

        assertEquals(List.of(), getTriedEndpoints());
        assertEquals("Only insecure WebSocket endpoints were found (ws://example.org:5280/ws),"
                        + " but the connection configuration requires secure endpoints", failure.toString());
        assertNull(attemptState.getConnectedWebSocket());
    }

    @Test
    public void insecureEndpointIsTriedLastIfSecurityIsOptional() throws InterruptedException, XmppStringprepException {
        WebSocketConnectionAttemptState attemptState = createAttemptState(SecurityMode.ifpossible, true, true,
                        webSocket -> {
                            if (webSocket.isConnectionSecure()) {
                                webSocket.failed();
                            } else {
                                webSocket.connected();
                            }
                        });

        assertNull(attemptState.establishWebSocketConnection());

        assertEquals(List.of(SECURE_ENDPOINT, INSECURE_ENDPOINT), getTriedEndpoints());
        assertSame(webSockets.get(1), attemptState.getConnectedWebSocket());
    }

    @Test
    public void onlyInsecureEndpointIsTriedIfSecurityIsDisabled() throws InterruptedException, XmppStringprepException {
        WebSocketConnectionAttemptState attemptState = createAttemptState(SecurityMode.disabled, true, true,
                        TestWebSocket::connected);

        assertNull(attemptState.establishWebSocketConnection());

        assertEquals(List.of(INSECURE_ENDPOINT), getTriedEndpoints());
        assertSame(webSockets.get(0), attemptState.getConnectedWebSocket());
    }

    @Test
    public void failureIsReportedIfServerDoesNotAnswerInTime() throws InterruptedException, XmppStringprepException {
        // The WebSocket gets neither connected, nor does it fail.
        WebSocketConnectionAttemptState attemptState = createAttemptState(SecurityMode.required, true, false,
                        webSocket -> { });

        WebSocketConnectionAttemptState.FailedToConnectToAnyWebSocketEndpoint failure = assertInstanceOf(
                        WebSocketConnectionAttemptState.FailedToConnectToAnyWebSocketEndpoint.class,
                        attemptState.establishWebSocketConnection());

        assertEquals(1, failure.getFailures().size());
        assertInstanceOf(NoResponseException.class, failure.getFailures().get(0));
        assertTrue(failure.toString().contains("Timeout was " + REPLY_TIMEOUT + "ms"), failure.toString());
        assertTrue(failure.toString().contains(SECURE_ENDPOINT.toString()), failure.toString());
        assertTrue(webSockets.get(0).isDisconnected());
    }

    @Test
    public void nextEndpointIsTriedIfServerDoesNotAnswerInTime() throws InterruptedException, XmppStringprepException {
        WebSocketConnectionAttemptState attemptState = createAttemptState(SecurityMode.ifpossible, true, true,
                        webSocket -> {
                            if (!webSocket.isConnectionSecure()) {
                                // The WebSocket which was given up on gets connected too late. It must not be used.
                                webSockets.get(0).connected();
                                webSocket.connected();
                            }
                        });

        assertNull(attemptState.establishWebSocketConnection());

        assertSame(webSockets.get(1), attemptState.getConnectedWebSocket());
        assertTrue(webSockets.get(0).isDisconnected());
        assertFalse(webSockets.get(1).isDisconnected());
    }

    @Test
    public void webSocketIsDisconnectedIfThreadIsInterrupted() throws XmppStringprepException {
        WebSocketConnectionAttemptState attemptState = createAttemptState(SecurityMode.required, true, false,
                        webSocket -> { });

        Thread.currentThread().interrupt();
        assertThrows(InterruptedException.class, attemptState::establishWebSocketConnection);

        assertTrue(webSockets.get(0).isDisconnected());
    }

    private List<Object> getTriedEndpoints() {
        List<Object> endpoints = new ArrayList<>();
        for (AbstractWebSocket webSocket : webSockets) {
            endpoints.add(webSocket.getEndpoint());
        }
        return endpoints;
    }

    /**
     * Creates the state under test.
     *
     * @param securityMode the security mode of the connection.
     * @param secureEndpoint whether a secure endpoint was discovered.
     * @param insecureEndpoint whether an insecure endpoint was discovered.
     * @param onCreated invoked with every WebSocket that got created.
     * @return the state under test.
     * @throws XmppStringprepException if the XMPP address is invalid.
     */
    private WebSocketConnectionAttemptState createAttemptState(SecurityMode securityMode, boolean secureEndpoint,
                    boolean insecureEndpoint, Consumer<TestWebSocket> onCreated) throws XmppStringprepException {
        ModularXmppClientToServerConnectionConfiguration.Builder builder = ModularXmppClientToServerConnectionConfiguration
                        .builder();
        XmppWebSocketTransportModuleDescriptor descriptor = (XmppWebSocketTransportModuleDescriptor) XmppWebSocketTransportModuleDescriptor
                        .getBuilder(builder).build();
        builder.removeAllModules();
        builder.addModule(descriptor);
        builder.setXmppAddressAndPassword("user@example.org", "password");
        builder.setSecurityMode(securityMode);
        ModularXmppClientToServerConnection connection = new ModularXmppClientToServerConnection(builder.build());
        connection.setReplyTimeout(REPLY_TIMEOUT);
        ModularXmppClientToServerConnectionInternal connectionInternal = mock(
                        ModularXmppClientToServerConnectionInternal.class,
                        withSettings().useConstructor(connection, null, null, null));

        WebSocketRemoteConnectionEndpointLookup.Result result = new WebSocketRemoteConnectionEndpointLookup.Result(
                        secureEndpoint ? List.of(SECURE_ENDPOINT) : List.of(),
                        insecureEndpoint ? List.of(INSECURE_ENDPOINT) : List.of(),
                        Collections.emptyList());
        XmppWebSocketTransportModule.XmppWebSocketTransport transport = new XmppWebSocketTransportModule(descriptor,
                        connectionInternal).getTransport();
        WebSocketFactory factory = (endpoint, internal) -> {
            TestWebSocket webSocket = new TestWebSocket(endpoint, internal);
            webSockets.add(webSocket);
            onCreated.accept(webSocket);
            return webSocket;
        };

        return new WebSocketConnectionAttemptState(connectionInternal, transport.new DiscoveredWebSocketEndpoints(result),
                        factory);
    }
}
