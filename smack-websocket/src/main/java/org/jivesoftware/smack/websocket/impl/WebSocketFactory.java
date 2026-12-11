/*
 *
 * Copyright 2020-2021 Florian Schmaus.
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

import org.jivesoftware.smack.websocket.rce.WebSocketRemoteConnectionEndpoint;

public interface WebSocketFactory {

    /**
     * Create a new WebSocket for the given endpoint.
     *
     * @param endpoint the endpoint the WebSocket is going to connect to.
     * @param connectionHandle the opaque connection handle, to be passed to the constructor of
     *        {@link AbstractWebSocket}.
     * @return a new WebSocket.
     */
    AbstractWebSocket create(WebSocketRemoteConnectionEndpoint endpoint, WebSocketConnectionHandle connectionHandle);

}
