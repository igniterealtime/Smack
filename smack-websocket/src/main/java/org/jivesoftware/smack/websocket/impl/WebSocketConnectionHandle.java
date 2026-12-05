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
package org.jivesoftware.smack.websocket.impl;

import org.jivesoftware.smack.c2s.internal.ModularXmppClientToServerConnectionInternal;
import org.jivesoftware.smack.util.Objects;

/**
 * An opaque handle of the connection a WebSocket is created for. A {@link WebSocketFactory} passes the handle on to
 * the constructor of the {@link AbstractWebSocket} it creates.
 * <p>
 * The handle intentionally exposes nothing. WebSocket factories can be provided by the user, and Smack's internal
 * connection interface must not be reachable by the user.
 * </p>
 */
public final class WebSocketConnectionHandle {

    private final ModularXmppClientToServerConnectionInternal connectionInternal;

    /**
     * Create a new handle. Only code which already has access to the internal connection interface is able to do so.
     *
     * @param connectionInternal the internal connection interface.
     */
    public WebSocketConnectionHandle(ModularXmppClientToServerConnectionInternal connectionInternal) {
        this.connectionInternal = Objects.requireNonNull(connectionInternal, "connectionInternal must not be null");
    }

    ModularXmppClientToServerConnectionInternal getConnectionInternal() {
        return connectionInternal;
    }
}
