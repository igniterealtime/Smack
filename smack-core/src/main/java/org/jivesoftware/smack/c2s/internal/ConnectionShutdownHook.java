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
package org.jivesoftware.smack.c2s.internal;

import java.util.List;

import org.jivesoftware.smack.packet.TopLevelStreamElement;

/**
 * A hook which is invoked when a modular connection is shut down. Connection modules register such a hook via
 * {@link ModularXmppClientToServerConnectionInternal#addConnectionShutdownHook(ConnectionShutdownHook)}.
 * <p>
 * The methods of this hook are invoked while the connection is locked, potentially by a thread which is shared by
 * multiple connections. Therefore, they must not block and must not invoke code provided by the user. A runtime
 * exception thrown by a method of this hook is logged and does not abort the shutdown of the connection.
 * </p>
 */
public interface ConnectionShutdownHook {

    /**
     * Invoked if the connection is shut down orderly, right before the outgoing queue is shut down and the closing
     * stream element is made available to the transport. Elements which should be sent prior the closing stream
     * element can still be provided as priority elements, see {@link OutgoingElementHook#pollPriorityElement()}.
     */
    default void beforeStreamClose() {
    }

    /**
     * Invoked after a connection which was connected got disconnected.
     *
     * @param instant <code>true</code> if the connection was shut down instantly, that is, without closing the stream.
     *        This is especially the case if the connection is shut down because of a connection error.
     * @param cause the exception which caused the shutdown, or <code>null</code> if the shutdown was requested.
     * @param unsentElements the elements which were in the outgoing queue of the connection, but which have not been
     *        handed to the transport, in the order in which they were sent.
     */
    default void afterDisconnect(boolean instant, Exception cause, List<TopLevelStreamElement> unsentElements) {
    }

    /**
     * Invoked if the user requested to disconnect the connection, by means of an orderly shutdown, even though the
     * connection is not connected. A module which retains state of a previous connection in order to continue it,
     * like stream management does for a resumable stream, has to consider this as the request to give up this state.
     * Note that {@link #afterDisconnect(boolean, Exception, List)} is not invoked in this case.
     */
    default void disconnectRequestedWhileDisconnected() {
    }

}
