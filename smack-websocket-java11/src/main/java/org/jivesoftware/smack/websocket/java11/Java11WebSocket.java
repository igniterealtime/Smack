/*
 *
 * Copyright 2021-2025 Florian Schmaus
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
package org.jivesoftware.smack.websocket.java11;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;

import javax.net.ssl.SSLSession;

import org.jivesoftware.smack.c2s.internal.ModularXmppClientToServerConnectionInternal;
import org.jivesoftware.smack.util.LazyStringBuilder;
import org.jivesoftware.smack.websocket.impl.AbstractWebSocket;
import org.jivesoftware.smack.websocket.rce.WebSocketRemoteConnectionEndpoint;

public final class Java11WebSocket extends AbstractWebSocket {

    /**
     * How long to wait for the close frame to be sent. Usually it is sent right away, unless the server does not read
     * what we send. The connection is locked in the meantime, hence this must be short.
     */
    private static final int CLOSE_TIMEOUT_SECONDS = 2;

    /**
     * How long the opening handshake may continue after the reply timeout of the connection expired.
     */
    private static final Duration HANDSHAKE_GRACE_PERIOD = Duration.ofSeconds(1);

    /**
     * The established WebSocket, or <code>null</code> if it was not connected yet.
     */
    private volatile WebSocket webSocket;

    /**
     * Set once this WebSocket got disconnected. Afterwards, everything reported for this WebSocket is ignored, for
     * example that a pending send operation failed because of the disconnect. The connection may already use a new
     * WebSocket, to which it would be attributed otherwise.
     */
    private volatile boolean disconnected;

    enum PingPong {
        ping,
        pong,
    };

    Java11WebSocket(WebSocketRemoteConnectionEndpoint endpoint,
                    ModularXmppClientToServerConnectionInternal connectionInternal) {
        super(endpoint, connectionInternal);

        final WebSocket.Listener listener = new WebSocket.Listener() {
            @Override
            public void onOpen(WebSocket webSocket) {
                LOGGER.finer(webSocket + " opened");
                webSocket.request(1);
            }

            LazyStringBuilder received = new LazyStringBuilder();

            @Override
            public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                if (disconnected) {
                    return null;
                }

                received.append(data);
                webSocket.request(1);

                if (last) {
                    String wholeMessage = received.toString();
                    received = new LazyStringBuilder();
                    onIncomingWebSocketElement(wholeMessage);
                }

                return null;
            }

            @Override
            public void onError(WebSocket webSocket, Throwable error) {
                onWebSocketFailureUnlessDisconnected(error);
            }

            @Override
            public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
                LOGGER.finer(webSocket + " closed with status code " + statusCode + ". Provided reason: " + reason);
                // TODO: What should we do here? What if some server implementation closes the WebSocket out of the
                // blue? Ideally, we should react on this. Some situation in the okhttp implementation.
                return null;
            }

            @Override
            public CompletionStage<?> onPing(WebSocket webSocket, ByteBuffer message) {
                logPingPong(PingPong.ping, webSocket, message);

                webSocket.request(1);
                return null;
            }

            @Override
            public CompletionStage<?> onPong(WebSocket webSocket, ByteBuffer message) {
                logPingPong(PingPong.pong, webSocket, message);

                webSocket.request(1);
                return null;
            }

            private void logPingPong(PingPong pingPong, WebSocket webSocket, ByteBuffer message) {
                final Level pingPongLogLevel = Level.FINER;
                if (!LOGGER.isLoggable(pingPongLogLevel)) {
                    return;
                }

                LOGGER.log(pingPongLogLevel, "Received " + pingPong + " over " + webSocket + ". Message: " + message);
            }
        };

        var httpClientBuilder = HttpClient.newBuilder();
        var smackTlsContext = connectionInternal.getSmackTlsContext();
        if (smackTlsContext != null) {
            httpClientBuilder.sslContext(smackTlsContext.sslContext);
        }

        final URI uri = endpoint.getUri();
        var httpClient = httpClientBuilder.build();
        var webSocketBuilder = httpClient.newWebSocketBuilder()
                        .subprotocols(SEC_WEBSOCKET_PROTOCOL_HEADER_FILED_VALUE_XMPP);
        // Checking if connection is not null is only necessary since we use mocked objects where it may be null in test
        // cases. Otherwise, the 'connection' field will always be non-null.
        if (connectionInternal.connection != null) {
            // The opening handshake can not be aborted. Hence limit how long it takes, as otherwise the TCP connection
            // to a server which never answers would stay open after we gave up on this WebSocket. This happens once the
            // reply timeout expired. Wait a bit longer here, so that it is always reported the same way.
            long replyTimeout = connectionInternal.connection.getReplyTimeout();
            webSocketBuilder.connectTimeout(Duration.ofMillis(replyTimeout).plus(HANDSHAKE_GRACE_PERIOD));
        }
        CompletionStage<WebSocket> webSocketFuture = webSocketBuilder.buildAsync(uri, listener);

        webSocketFuture.whenComplete((webSocket, throwable) -> {
            if (throwable != null) {
                onWebSocketFailure(throwable);
                return;
            }

            // Must be set before 'disconnected' is checked, as disconnect() does it the other way around. Hence at
            // least one of them closes the WebSocket if it gets connected and disconnected at the same time.
            this.webSocket = webSocket;
            if (disconnected) {
                LOGGER.log(Level.FINER, "Closing {0} as it was disconnected before it got connected", webSocket);
                webSocket.abort();
                return;
            }

            future.setResult(this);
        });
    }

    @Override
    protected void send(String element) {
        CompletableFuture<WebSocket> completableFuture = webSocket.sendText(element, true);
        try {
            completableFuture.get();
        } catch (ExecutionException e) {
            onWebSocketFailureUnlessDisconnected(e.getCause());
        } catch (InterruptedException e) {
            // This thread should never be interrupted, as it is a Smack internal thread.
            throw new AssertionError(e);
        }
    }

    @Override
    public void disconnect(int code, String message) {
        disconnected = true;

        final WebSocket webSocket = this.webSocket;
        if (webSocket == null) {
            // Not connected yet. The WebSocket is closed right away if it gets connected later. If the server never
            // answers, then the opening handshake times out.
            return;
        }

        try {
            if (!webSocket.isOutputClosed()) {
                CompletableFuture<WebSocket> completableFuture = webSocket.sendClose(code, message);
                completableFuture.get(CLOSE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            }
        } catch (ExecutionException e) {
            LOGGER.log(Level.WARNING, "Failed to send final close when disconnecting " + this, e);
        } catch (TimeoutException e) {
            LOGGER.log(Level.INFO, "Could not send final close in time when disconnecting " + this + ", aborting", e);
        } catch (InterruptedException e) {
            // This is invoked by the thread which disconnects the connection, which may be one of the user.
            Thread.currentThread().interrupt();
        } finally {
            // This also causes pending send operations to fail.
            webSocket.abort();
        }
    }

    @Override
    public SSLSession getSSLSession() {
        return null;
    }

    private void onWebSocketFailureUnlessDisconnected(Throwable throwable) {
        if (disconnected) {
            LOGGER.log(Level.FINER, "Ignoring failure of " + this + " as it got disconnected", throwable);
            return;
        }
        onWebSocketFailure(throwable);
    }
}
