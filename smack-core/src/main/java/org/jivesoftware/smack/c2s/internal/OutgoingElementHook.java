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

import org.jivesoftware.smack.packet.TopLevelStreamElement;

/**
 * A hook into the flow of the outgoing top-level stream elements of a modular connection. Connection modules register
 * such a hook via {@link ModularXmppClientToServerConnectionInternal#addOutgoingElementHook(OutgoingElementHook)}.
 * <p>
 * Elements which are sent via the connection are put into the connection's outgoing queue, from where the transport
 * retrieves them via {@link ModularXmppClientToServerConnectionInternal#pollNextOutgoingElement()}. The methods of
 * this hook, with the exception of {@link #acceptsElementsWhileDisconnected()} and
 * {@link #offerWhileDisconnected(TopLevelStreamElement)}, are invoked when the transport does so. This means they
 * are invoked by the thread of the transport which writes, which is typically a thread shared by multiple
 * connections. A runtime exception or an error thrown by one of those methods is reported as connection error.
 * </p>
 * <p>
 * {@link #acceptsElementsWhileDisconnected()} and {@link #offerWhileDisconnected(TopLevelStreamElement)} are invoked
 * by the threads which send elements, the latter also by a thread whose attempt to connect failed. They may be
 * invoked concurrently, and while the connection is locked.
 * </p>
 * <p>
 * Hence, none of the methods of this hook must block.
 * </p>
 */
public interface OutgoingElementHook {

    /**
     * Check if this hook has a priority element. If this method returns <code>true</code>, then a subsequent call of
     * {@link #pollPriorityElement()} must return an element, unless the connection got disconnected in between.
     *
     * @return <code>true</code> if this hook has a priority element.
     */
    default boolean hasPriorityElement() {
        return false;
    }

    /**
     * Retrieve the next priority element of this hook, if there is one. Priority elements are sent prior the elements
     * in the outgoing queue of the connection. They are the mean for a module to send an element without blocking,
     * especially from the thread which reads from the transport, which must not wait for free space in the outgoing
     * queue.
     * <p>
     * Once the closing stream element was handed to the transport, the connection does not ask the hooks for priority
     * elements any more, until it got disconnected, as nothing must be sent after the closing stream element. A
     * priority element which is still pending at this point is not sent.
     * </p>
     *
     * @return the next priority element or <code>null</code>.
     */
    default TopLevelStreamElement pollPriorityElement() {
        return null;
    }

    /**
     * Check if the outgoing queue of the connection should be put on hold. While the queue is on hold, the transport
     * does not retrieve any elements from it. Priority elements are not affected by this. A module which no longer
     * holds the queue has to invoke
     * {@link ModularXmppClientToServerConnectionInternal#notifyAboutNewOutgoingElements()}.
     * <p>
     * The connection ignores the hold once it is disconnected orderly, from the moment on it sends its unavailable
     * presence, and at the latest once the stream is about to be closed. The elements in the outgoing queue are then
     * sent ahead of the closing stream element. This includes the elements which other threads send until the
     * connection no longer accepts elements, hence more elements may be sent than the hook wanted to allow.
     * </p>
     *
     * @return <code>true</code> if the outgoing queue should be put on hold.
     */
    default boolean isOutgoingQueueOnHold() {
        return false;
    }

    /**
     * Invoked for every outgoing top-level stream element right before it is handed to the transport, including the
     * priority elements. The order of the invocations is the order in which the elements are sent.
     *
     * @param element the element which is about to be sent.
     */
    default void onElementHandedToTransport(TopLevelStreamElement element) {
    }

    /**
     * Check if this hook is currently willing to accept elements, even though the connection is not connected, or
     * even though its stream is not established yet. See {@link #offerWhileDisconnected(TopLevelStreamElement)}.
     * <p>
     * A hook for which this method returns <code>true</code> is considered to be responsible for the stanzas which
     * can not be sent: if it does not accept such a stanza, then the sender is notified that the connection is not
     * connected. Note that this method is not asked for the elements which are offered because an attempt to connect
     * failed, see {@link #offerWhileDisconnected(TopLevelStreamElement)}.
     * </p>
     *
     * @return <code>true</code> if elements are accepted while disconnected.
     */
    default boolean acceptsElementsWhileDisconnected() {
        return false;
    }

    /**
     * Offer an element which was sent while the connection is not able to send it, because it is not connected or
     * because it is currently being disconnected. A hook which accepts the element becomes responsible for it. If no
     * hook accepts the element, then the sender is notified that the connection is not connected.
     * <p>
     * A stanza is also offered if it is sent while the connection is connected, but before a resource is bound to its
     * stream, by a thread which is not the one that establishes the stream. Such a stanza would otherwise be sent via
     * a stream which is potentially not even authenticated. If no hook accepts the stanza, and if no hook
     * {@link #acceptsElementsWhileDisconnected() accepts elements while disconnected}, then the stanza is sent.
     * </p>
     * <p>
     * In those cases, this method is invoked by the thread which sends the element, and a runtime exception it throws
     * is thrown to the sender.
     * </p>
     * <p>
     * If an attempt to connect fails, then the elements which are still in the outgoing queue of the connection are
     * offered as well. Those are the elements which were sent during the attempt and which the transport did not
     * retrieve. This includes elements of the attempt itself, like the stream open, and possibly a stanza which was
     * already offered when it was sent, but which no hook was responsible for. Here, this method is invoked by the
     * thread which tried to connect, potentially after the method which sent the element returned. An element which
     * no hook accepts is discarded, and nobody is notified about this. A runtime exception thrown by a hook is logged,
     * and the hook is considered to not have accepted the element.
     * </p>
     * <p>
     * This method may be invoked concurrently, and while the connection is locked. Therefore, it must not block and
     * must not invoke code provided by the user.
     * </p>
     *
     * @param element the element which was sent.
     * @return <code>true</code> if this hook accepted the element.
     */
    default boolean offerWhileDisconnected(TopLevelStreamElement element) {
        return false;
    }

}
