/*
 *
 * Copyright 2020 Florian Schmaus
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

/**
 * Smack's internal API for client-to-server (c2s) connections.
 * <p>
 * The central type is {@link org.jivesoftware.smack.c2s.internal.ModularXmppClientToServerConnectionInternal}, which
 * the modules, states and transports of a modular connection use to interact with the connection. Its methods are
 * public, since its users live in various packages. This is not an issue, because a user of the connection is not
 * able to obtain a reference to it: Smack never hands it out via the connection, its modules, or any event or
 * exception.
 * </p>
 * <p>
 * The same holds for the other direction. If the connection needs to call into a module, the module registers a hook
 * object (for example an {@link org.jivesoftware.smack.XmppInputOutputFilter}) via the internal connection interface.
 * The hook is typically a private inner class of the module. Hence, the public methods of a module, which the user can
 * obtain via
 * {@link org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection#getConnectionModuleFor(Class)}, are
 * exclusively user API.
 * </p>
 * <p>
 * The only way to obtain the internal connection interface is by design: whoever implements a
 * {@link org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionModuleDescriptor} or a
 * {@link org.jivesoftware.smack.fsm.StateDescriptor}, that is, whoever extends the connection with a new module, is
 * handed the internal connection interface.
 * </p>
 */
package org.jivesoftware.smack.c2s.internal;
