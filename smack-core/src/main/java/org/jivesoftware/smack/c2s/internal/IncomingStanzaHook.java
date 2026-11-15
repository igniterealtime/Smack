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

/**
 * A hook which is invoked for every incoming stanza of a modular connection. Connection modules register such a hook
 * via {@link ModularXmppClientToServerConnectionInternal#addIncomingStanzaHook(IncomingStanzaHook)}.
 * <p>
 * The hook is invoked by the thread which reads from the transport. This is typically a thread shared by multiple
 * connections, so the hook must not block.
 * </p>
 */
public interface IncomingStanzaHook {

    /**
     * Invoked after an incoming stanza, that is a message, presence or IQ, was processed by the connection. The hook
     * is invoked in the order the stanzas were received, and before the next element of the stream is processed. It is
     * also invoked if the stanza could not be parsed.
     */
    void onIncomingStanzaProcessed();

}
