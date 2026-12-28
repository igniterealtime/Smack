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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;

import org.jivesoftware.smack.ConnectionConfiguration.SecurityMode;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.SmackException.NoResponseException;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.c2s.internal.ModularXmppClientToServerConnectionInternal;
import org.jivesoftware.smack.websocket.impl.WebSocketConnectionHandle;
import org.jivesoftware.smack.websocket.rce.WebSocketRemoteConnectionEndpoint;

import org.junit.jupiter.api.Test;
import org.jxmpp.stringprep.XmppStringprepException;

public class XmppWebSocketTransportModuleTest {
    @Test
    public void createWebSocketModuleConnectionInstanceTest() throws URISyntaxException, XmppStringprepException {
        ModularXmppClientToServerConnectionConfiguration.Builder builder = ModularXmppClientToServerConnectionConfiguration
                .builder();

        builder.removeAllModules();
        builder.addModule(XmppWebSocketTransportModuleDescriptor.class);
        builder.setXmppAddressAndPassword("user5@localhost.org", "user5");
        builder.setHost("localhost.org");

        XmppWebSocketTransportModuleDescriptor.Builder websocketBuilder = XmppWebSocketTransportModuleDescriptor.getBuilder(builder);
        websocketBuilder.explicitlySetWebSocketEndpointAndDiscovery(new URI("wss://localhost.org:7443/ws/"), false);

        ModularXmppClientToServerConnectionConfiguration config = builder.build();
        ModularXmppClientToServerConnection connection = new ModularXmppClientToServerConnection(config);
        assertNotNull(connection);
    }

    @Test
    public void connectOnlyTriesSecureEndpointsIfSecurityIsRequired() throws URISyntaxException, XmppStringprepException {
        ModularXmppClientToServerConnectionConfiguration.Builder builder = ModularXmppClientToServerConnectionConfiguration
                        .builder();
        List<WebSocketRemoteConnectionEndpoint> triedEndpoints = new CopyOnWriteArrayList<>();
        // The endpoint discovery is disabled, as it would access the network. But the implicit endpoints, some of which
        // are insecure, are still used.
        builder.removeAllModules();
        builder.addModule(XmppWebSocketTransportModuleDescriptor.getBuilder(builder)
                        .explicitlySetWebSocketEndpointAndDiscovery("wss://example.org/ws", false)
                        .setWebSocketFactory((endpoint, internal) -> {
                            triedEndpoints.add(endpoint);
                            TestWebSocket webSocket = new TestWebSocket(endpoint, internal);
                            webSocket.failed();
                            return webSocket;
                        })
                        .build());
        builder.setXmppAddressAndPassword("user@example.org", "password");
        builder.setSecurityMode(SecurityMode.required);
        ModularXmppClientToServerConnection connection = new ModularXmppClientToServerConnection(builder.build());

        assertThrows(SmackException.class, connection::connect);

        assertFalse(triedEndpoints.isEmpty());
        for (WebSocketRemoteConnectionEndpoint endpoint : triedEndpoints) {
            assertTrue(endpoint.isSecureEndpoint(), "Tried to connect to " + endpoint);
        }
    }

    /**
     * If the end of a WebSocket is still being reported after the WebSocket got disconnected, then the connection must
     * not be connected again, as what is reported would be attributed to the new WebSocket.
     *
     * @throws URISyntaxException if the URI of the endpoint is invalid.
     * @throws XmppStringprepException if the XMPP address is invalid.
     * @throws InterruptedException if the calling thread was interrupted.
     */
    @Test
    public void connectWaitsUntilEndOfPreviousWebSocketIsReported() throws URISyntaxException, XmppStringprepException,
                    InterruptedException {
        CountDownLatch reporting = new CountDownLatch(1);
        CountDownLatch finishReport = new CountDownLatch(1);
        // Blocks the thread which reports. It is not the one of the connection, which would handle what is reported.
        ModularXmppClientToServerConnectionInternal reportedTo = mock(ModularXmppClientToServerConnectionInternal.class);
        doAnswer(invocation -> {
            reporting.countDown();
            finishReport.await();
            return null;
        }).when(reportedTo).notifyConnectionError(any());

        List<TestWebSocket> webSockets = new CopyOnWriteArrayList<>();
        Thread reporter = new Thread(() -> webSockets.get(0).closed(1001, ""), "reporter");
        reporter.setDaemon(true);

        ModularXmppClientToServerConnectionConfiguration.Builder builder = ModularXmppClientToServerConnectionConfiguration
                        .builder();
        builder.removeAllModules();
        builder.addModule(XmppWebSocketTransportModuleDescriptor.getBuilder(builder)
                        .explicitlySetWebSocketEndpointAndDiscovery("wss://example.org/ws", false)
                        .disableImplicitWebsocketEndpoint()
                        .setWebSocketFactory((endpoint, internal) -> {
                            TestWebSocket webSocket = new TestWebSocket(endpoint, new WebSocketConnectionHandle(reportedTo));
                            webSockets.add(webSocket);
                            if (webSockets.size() > 1) {
                                webSocket.failed();
                                return webSocket;
                            }

                            webSocket.connected();
                            reporter.start();
                            assertDoesNotThrow(() -> reporting.await());
                            return webSocket;
                        })
                        .build());
        builder.setXmppAddressAndPassword("user@example.org", "password");
        ModularXmppClientToServerConnection connection = new ModularXmppClientToServerConnection(builder.build());
        connection.setReplyTimeout(200);

        // The WebSocket is used, but the stream is never opened by the server.
        assertThrows(NoResponseException.class, connection::connect);
        assertTrue(webSockets.get(0).isDisconnected());

        IOException exception = assertThrows(IOException.class, connection::connect);
        assertTrue(exception.getMessage().contains("its previous connection is still being processed"),
                        exception.getMessage());
        assertEquals(1, webSockets.size());

        finishReport.countDown();
        reporter.join();
        // The elements which are sent via the WebSocket are reported by another thread, for which connect() waits.
        connection.setReplyTimeout(20 * 1000);
        assertThrows(SmackException.class, connection::connect);
        assertEquals(2, webSockets.size());
    }

    @Test
    public void createDescriptorTest() throws URISyntaxException, XmppStringprepException {
        XmppWebSocketTransportModuleDescriptor websocketTransportModuleDescriptor = getWebSocketDescriptor();
        assertNotNull(websocketTransportModuleDescriptor);
    }

    @Test
    public void lookupConnectionEndpointsTest() throws URISyntaxException {
        XmppWebSocketTransportModuleDescriptor websocketTransportModuleDescriptor = getWebSocketDescriptor();
        ModularXmppClientToServerConnectionInternal connectionInternal = mock(ModularXmppClientToServerConnectionInternal.class);

        XmppWebSocketTransportModule transportModule
                        = new XmppWebSocketTransportModule(websocketTransportModuleDescriptor, connectionInternal);

        XmppWebSocketTransportModule.XmppWebSocketTransport transport = transportModule.getTransport();
        assertNotNull(transport.lookupConnectionEndpoints());

    }

    private static XmppWebSocketTransportModuleDescriptor getWebSocketDescriptor() throws URISyntaxException {
        ModularXmppClientToServerConnectionConfiguration.Builder builder = ModularXmppClientToServerConnectionConfiguration
                .builder();

        XmppWebSocketTransportModuleDescriptor.Builder websocketBuilder = XmppWebSocketTransportModuleDescriptor.getBuilder(builder);
        websocketBuilder.explicitlySetWebSocketEndpointAndDiscovery(new URI("wss://localhost.org:7443/ws/"), false);
        return (XmppWebSocketTransportModuleDescriptor) websocketBuilder.build();
    }
}
