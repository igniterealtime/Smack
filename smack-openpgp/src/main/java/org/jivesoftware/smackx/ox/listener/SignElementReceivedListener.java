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

import org.jivesoftware.smackx.ox.OpenPgpContact;
import org.jivesoftware.smackx.ox.OpenPgpFingerprint;
import org.jivesoftware.smackx.ox.OpenPgpManager;
import org.jivesoftware.smackx.ox.OpenPgpMessage;
import org.jivesoftware.smackx.ox.crypto.OpenPgpProvider;
import org.jivesoftware.smackx.ox.element.SignElement;

import org.jxmpp.jid.EntityBareJid;

public interface SignElementReceivedListener {

    /**
     * A {@link SignElement} has been received and successfully been verified.
     * This listener is intended to be used by implementors of different OX usage profiles.
     * <p>
     * The message is signed by a key of the sender, but not necessarily by one that is trusted, see
     * {@link OpenPgpContact#distrust(OpenPgpFingerprint)}. Smack neither checks the timestamp of the message, see
     * {@link SignElement#getTimestamp()}, nor if the same message was already received before.
     * </p>
     * <p>
     * The messages of a sender are processed one after the other. Therefore, implementations must not wait for a further
     * message of the same sender.
     * </p>
     * @param sender the JID of the sender. If the current {@link OpenPgpProvider} has a store, then
     * {@link OpenPgpManager#getOpenPgpContact(EntityBareJid)} returns the contact.
     * @param originalMessage original message containing the {@link SignElement}
     * @param signElement the {@link SignElement} itself
     * @param openPgpMessage the message with its verified signatures
     */
    void signElementReceived(EntityBareJid sender, Message originalMessage, SignElement signElement, OpenPgpMessage openPgpMessage);

}
