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

import java.io.IOException;

import javax.net.ssl.SSLSession;

import org.jivesoftware.smack.c2s.internal.ModularXmppClientToServerConnectionInternal;
import org.jivesoftware.smack.websocket.impl.AbstractWebSocket;
import org.jivesoftware.smack.websocket.rce.WebSocketRemoteConnectionEndpoint;

/**
 * A WebSocket which does not use the network. The test decides if, and when, it gets connected.
 */
final class TestWebSocket extends AbstractWebSocket {

    private boolean disconnected;

    TestWebSocket(WebSocketRemoteConnectionEndpoint endpoint,
                    ModularXmppClientToServerConnectionInternal connectionInternal) {
        super(endpoint, connectionInternal);
    }

    void connected() {
        future.setResult(this);
    }

    void failed() {
        future.setException(new IOException("Can not connect to " + endpoint));
    }

    boolean isDisconnected() {
        return disconnected;
    }

    @Override
    protected void send(String element) {
    }

    @Override
    public void disconnect(int code, String message) {
        disconnected = true;
    }

    @Override
    public SSLSession getSSLSession() {
        return null;
    }
}
