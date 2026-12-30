/*
 *
 * Copyright 2020 Florian Schmaus.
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
package org.jivesoftware.smackx.pep;

import org.jivesoftware.smack.packet.ExtensionElement;
import org.jivesoftware.smack.packet.Message;

import org.jxmpp.jid.EntityBareJid;

/**
 * A listener for the events of a PEP node.
 *
 * @param <E> the type of the payload.
 * @see PepManager#addPepEventListener(String, Class, PepEventListener)
 */
public interface PepEventListener<E extends ExtensionElement> {

    /**
     * Called for every published item which has a payload of the expected type.
     *
     * @param from the entity whose PEP node published the item.
     * @param event the payload of the item.
     * @param id the ID of the item.
     * @param carrierMessage the message stanza containing the PEP event.
     */
    void onPepEvent(EntityBareJid from, E event, String id, Message carrierMessage);

    /**
     * Called for every published item without a payload. Such notifications are sent if the PEP node is configured to not
     * deliver payloads. The item has to be requested from the node if its payload is of interest. Does nothing by default.
     *
     * @param from the entity whose PEP node published the item.
     * @param id the ID of the item, or <code>null</code> if the notification has none.
     * @param carrierMessage the message stanza containing the PEP event.
     * @since 4.5.2
     */
    default void onPepEventWithoutPayload(EntityBareJid from, String id, Message carrierMessage) {
    }

}
