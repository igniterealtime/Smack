/*
 *
 * Copyright 2018 Paul Schaub.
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
package org.jivesoftware.smackx.ox.listener;

import org.jivesoftware.smack.packet.Message;

import org.jivesoftware.smackx.ox.OpenPgpManager;
import org.jivesoftware.smackx.ox.OpenPgpMessage;
import org.jivesoftware.smackx.ox.crypto.OpenPgpProvider;
import org.jivesoftware.smackx.ox.element.CryptElement;

import org.jxmpp.jid.EntityBareJid;

public interface CryptElementReceivedListener {

    /**
     * A {@link CryptElement} has been received and successfully decrypted.
     * This listener is intended to be used by implementors of different OX usage profiles.
     * <p>
     * The message is not signed. Therefore it is not known if it was really written by the sender, and its recipients, see
     * {@link CryptElement#getTo()}, are not checked. Furthermore, Smack neither checks the timestamp of the message, see
     * {@link CryptElement#getTimestamp()}, nor if the same message was already received before.
     * </p>
     * <p>
     * The messages of a sender are processed one after the other. Therefore, implementations must not wait for a further
     * message of the same sender.
     * </p>
     * @param sender the JID of the sender. If the current {@link OpenPgpProvider} has a store, then
     * {@link OpenPgpManager#getOpenPgpContact(EntityBareJid)} returns the contact.
     * @param originalMessage original message which contains the {@link CryptElement}.
     * @param cryptElement the {@link CryptElement} itself.
     * @param openPgpMessage the decrypted message
     */
    void cryptElementReceived(EntityBareJid sender, Message originalMessage, CryptElement cryptElement, OpenPgpMessage openPgpMessage);
}
