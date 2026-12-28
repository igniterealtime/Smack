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
package org.jivesoftware.smack.websocket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.jivesoftware.smack.c2s.internal.ModularXmppClientToServerConnectionInternal;
import org.jivesoftware.smack.websocket.elements.WebSocketCloseElement;
import org.jivesoftware.smack.websocket.elements.WebSocketOpenElement;
import org.jivesoftware.smack.websocket.impl.WebSocketConnectionHandle;
import org.jivesoftware.smack.websocket.rce.SecureWebSocketRemoteConnectionEndpoint;

import org.junit.jupiter.api.Test;
import org.jxmpp.jid.JidTestUtil;
import org.mockito.InOrder;
import org.mockito.verification.VerificationMode;

/**
 * Tests what is reported to the connection once a WebSocket ended.
 */
public class WebSocketEndTest {

    private static final int GOING_AWAY = 1001;
    private static final String CLOSE_ELEMENT = "<close xmlns='urn:ietf:params:xml:ns:xmpp-framing'/>";
    private static final String GOING_AWAY_MESSAGE = "The server closed the WebSocket with status code 1001: bye";

    private final ModularXmppClientToServerConnectionInternal connectionInternal = mock(
                    ModularXmppClientToServerConnectionInternal.class);

    private final TestWebSocket webSocket = new TestWebSocket(
                    SecureWebSocketRemoteConnectionEndpoint.from("wss://example.org/ws"),
                    new WebSocketConnectionHandle(connectionInternal));

    @Test
    public void endIsConnectionErrorAndOnlyReportedOnce() {
        webSocket.connected();
        webSocket.closed(GOING_AWAY, "bye");
        webSocket.ended(new IOException("Failure after the WebSocket was closed"));

        verify(connectionInternal, times(1)).notifyConnectionError(any());
        verifyConnectionErrorMessage(times(1));
        verify(connectionInternal, never()).onStreamClosed();
    }

    @Test
    public void endBeforeWebSocketWasEstablishedFailsConnect() {
        webSocket.closed(GOING_AWAY, "bye");
        webSocket.connected();

        assertFalse(webSocket.getFuture().wasSuccessful());
        assertEquals("WebSocketException: " + GOING_AWAY_MESSAGE,
                        webSocket.getFuture().getExceptionIfAvailable().getMessage());
        verify(connectionInternal, never()).notifyConnectionError(any());
    }

    /**
     * If the WebSocket ends right after it was established, then the connection does not use it yet, and hence ignores
     * what is reported. But connect() must not wait for an answer to what is sent afterwards.
     */
    @Test
    public void endIsReportedAgainIfWebSocketIsUsedAfterwards() {
        webSocket.connected();
        webSocket.closed(GOING_AWAY, "bye");
        webSocket.send(new WebSocketOpenElement(JidTestUtil.EXAMPLE_ORG));

        verifyConnectionErrorMessage(times(2));
        assertEquals(List.of(), webSocket.getSent());
    }

    @Test
    public void endIsNoConnectionErrorIfServerClosedStream() {
        webSocket.connected();
        webSocket.incoming(CLOSE_ELEMENT);
        webSocket.closed(GOING_AWAY, "bye");
        // The connection also closes its stream now. This can not be sent any more, which is not an error either.
        webSocket.send(new WebSocketCloseElement());

        InOrder inOrder = inOrder(connectionInternal);
        inOrder.verify(connectionInternal, times(1)).onStreamClosed();
        inOrder.verify(connectionInternal, times(2)).onConnectionLostAfterStreamClosed(
                        argThat(e -> GOING_AWAY_MESSAGE.equals(e.getMessage())));
        inOrder.verify(connectionInternal, never()).onStreamClosed();
        verify(connectionInternal, never()).notifyConnectionError(any());
        assertEquals(List.of(), webSocket.getSent());
    }

    /**
     * Once we closed our stream, the server may close the WebSocket instead of closing its stream first.
     */
    @Test
    public void endClosesStreamOfServerImplicitlyIfWeClosedOurs() {
        webSocket.connected();
        webSocket.send(new WebSocketCloseElement());
        webSocket.ended(new IOException("Connection reset"));

        assertEquals(List.of(CLOSE_ELEMENT), webSocket.getSent());
        verify(connectionInternal, times(1)).onConnectionLostAfterStreamClosed(any());
        verify(connectionInternal, times(1)).onStreamClosed();
        verify(connectionInternal, never()).notifyConnectionError(any());
    }

    /**
     * The connection may already use a new WebSocket once it disconnected this one. An element which is still sent via
     * this one must not cause the end of this WebSocket to be attributed to the new one.
     */
    @Test
    public void endIsNotReportedAgainAfterDisconnect() {
        webSocket.connected();
        webSocket.closed(GOING_AWAY, "bye");
        webSocket.disconnect(GOING_AWAY, "");
        webSocket.send(new WebSocketOpenElement(JidTestUtil.EXAMPLE_ORG));
        webSocket.send(new WebSocketCloseElement());

        verifyConnectionErrorMessage(times(1));
        verify(connectionInternal, never()).onConnectionLostAfterStreamClosed(any());
        verify(connectionInternal, never()).onStreamClosed();
    }

    /**
     * What is reported wakes up the thread which disconnects this WebSocket. If the connection is connected again right
     * away, then this has to wait until the report is finished.
     */
    @Test
    public void previousConnectionIsStillProcessedWhileEndIsReported() {
        List<Boolean> reportingAccordingToReporter = new ArrayList<>();
        List<Boolean> reportingAccordingToOthers = new ArrayList<>();
        doAnswer(invocation -> {
            webSocket.disconnect(GOING_AWAY, "");
            reportingAccordingToReporter.add(webSocket.isReportingWebSocketEnd());
            reportingAccordingToOthers.add(CompletableFuture.supplyAsync(webSocket::isReportingWebSocketEnd).join());
            return null;
        }).when(connectionInternal).onConnectionLostAfterStreamClosed(any());

        webSocket.connected();
        webSocket.incoming(CLOSE_ELEMENT);
        webSocket.closed(GOING_AWAY, "bye");

        // The reporting thread must not wait for itself.
        assertEquals(List.of(false), reportingAccordingToReporter);
        assertEquals(List.of(true), reportingAccordingToOthers);
        assertFalse(webSocket.isReportingWebSocketEnd());
    }

    private void verifyConnectionErrorMessage(VerificationMode mode) {
        verify(connectionInternal, mode).notifyConnectionError(
                        argThat(e -> ("WebSocketException: " + GOING_AWAY_MESSAGE).equals(e.getMessage())));
    }
}
