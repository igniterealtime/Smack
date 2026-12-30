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
package org.jivesoftware.smackx.ox_im;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.jivesoftware.smack.Manager;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPConnection;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.chat2.ChatManager;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.MessageBuilder;
import org.jivesoftware.smack.packet.Presence;
import org.jivesoftware.smack.packet.XmlElement;
import org.jivesoftware.smack.roster.Roster;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.disco.ServiceDiscoveryManager;
import org.jivesoftware.smackx.eme.element.ExplicitMessageEncryptionElement;
import org.jivesoftware.smackx.hints.element.StoreHint;
import org.jivesoftware.smackx.ox.OpenPgpContact;
import org.jivesoftware.smackx.ox.OpenPgpManager;
import org.jivesoftware.smackx.ox.OpenPgpMessage;
import org.jivesoftware.smackx.ox.crypto.OpenPgpProvider;
import org.jivesoftware.smackx.ox.element.OpenPgpContentElement;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.element.SigncryptElement;
import org.jivesoftware.smackx.ox.exception.OpenPgpException;

import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.EntityBareJid;
import org.jxmpp.jid.Jid;
import org.pgpainless.key.OpenPgpV4Fingerprint;

/**
 * Entry point of Smacks API for XEP-0374: OpenPGP for XMPP: Instant Messaging.
 *
 * <h2>Setup</h2>
 *
 * In order to set up OX Instant Messaging, please first follow the setup routines of the {@link OpenPgpManager}, then
 * do the following steps:
 *
 * <h3>Acquire an {@link OXInstantMessagingManager} instance.</h3>
 *
 * <pre>
 * {@code
 * OXInstantMessagingManager instantManager = OXInstantMessagingManager.getInstanceFor(connection);
 * }
 * </pre>
 *
 * <h3>Listen for OX messages</h3>
 * In order to listen for incoming OX:IM messages, you have to register a listener.
 *
 * <pre>
 * {@code
 * instantManager.addOxMessageListener(
 *          new OxMessageListener() {
 *              @Override
 *              public void newIncomingOxMessage(EntityBareJid sender,
 *                                               Message originalMessage,
 *                                               SigncryptElement decryptedPayload,
 *                                               OpenPgpMessage openPgpMessage) {
 *                  Message.Body body = decryptedPayload.<Message.Body>getExtension(Message.Body.ELEMENT, Message.Body.NAMESPACE);
 *                  ...
 *              }
 *          });
 * }
 * </pre>
 *
 * See the documentation of {@link OpenPgpManager} on which messages are processed.
 *
 * <h3>Announcing support for OX:IM</h3>
 * Your contacts have to know, that you support message encrypting using the OpenPGP for XMPP: Instant Messaging profile.
 * There is nothing left to do, as the support for OX:IM is already announced once the instance was acquired. See
 * {@link #contactSupportsOxInstantMessaging(BareJid)} on how to determine whether a contact supports it.
 *
 * <h2>Sending messages</h2>
 * In order to send an OX:IM message, just do
 *
 * <pre>
 * {@code
 * instantManager.sendOxMessage(contactsJid, "Hello World");
 * }
 * </pre>
 *
 * The {@link OpenPgpProvider} chooses the keys of the contact. The following applies to
 * {@link org.jivesoftware.smackx.ox.crypto.PainlessOpenPgpProvider}. Other providers may choose the keys differently.
 * <br><br>
 * The keys of the contact are not fetched when a message is sent. If they are not yet known, for example because the contact
 * is not in the roster, then call {@link OpenPgpContact#updateKeys(XMPPConnection)} first. Use
 * {@link OpenPgpManager#getOpenPgpContact(EntityBareJid)} to get the {@link OpenPgpContact}.
 * <br><br>
 * Note, that you have to decide, whether to trust the contacts keys prior to sending a message, otherwise undecided
 * keys are not included in the encryption process. You can trust keys by calling
 * {@link OpenPgpContact#trust(OpenPgpV4Fingerprint)}. Same goes for your own key! It is already trusted if it was generated
 * or restored by the {@link OpenPgpManager}, but not if you imported it into the store yourself. In order to determine, whether
 * there are undecided keys, call {@link OpenPgpContact#hasUndecidedKeys()}. The trust state of a single key can be
 * determined using {@link OpenPgpContact#getTrust(OpenPgpV4Fingerprint)}. It is not possible to send a message if either the
 * contact or you have no trusted key that can be used.
 *
 * Note: This implementation does not yet have support for sending/receiving messages to/from MUCs.
 *
 * @see <a href="https://xmpp.org/extensions/xep-0374.html">
 *     XEP-0374: OpenPGP for XMPP: Instant Messaging</a>
 */
public final class OXInstantMessagingManager extends Manager {

    private static final Logger LOGGER = Logger.getLogger(OXInstantMessagingManager.class.getName());

    public static final String NAMESPACE_0 = "urn:xmpp:openpgp:im:0";

    private static final Map<XMPPConnection, OXInstantMessagingManager> INSTANCES = new WeakHashMap<>();

    private final Set<OxMessageListener> oxMessageListeners = new CopyOnWriteArraySet<>();
    private final OpenPgpManager openPgpManager;

    private OXInstantMessagingManager(final XMPPConnection connection) {
        super(connection);
        openPgpManager = OpenPgpManager.getInstanceFor(connection);
        openPgpManager.registerSigncryptReceivedListener(this::signcryptElementReceivedListener);
        announceSupportForOxInstantMessaging();
    }

    /**
     * Return an instance of the {@link OXInstantMessagingManager} that belongs to the given {@code connection}.
     *
     * @param connection XMPP connection
     * @return manager instance
     */
    public static synchronized OXInstantMessagingManager getInstanceFor(XMPPConnection connection) {
        OXInstantMessagingManager manager = INSTANCES.get(connection);

        if (manager == null) {
            manager = new OXInstantMessagingManager(connection);
            INSTANCES.put(connection, manager);
        }

        return manager;
    }

    /**
     * Add the OX:IM namespace as a feature to our disco features. This is already done when the instance of this manager is
     * created.
     */
    public void announceSupportForOxInstantMessaging() {
        ServiceDiscoveryManager.getInstanceFor(connection())
                .addFeature(NAMESPACE_0);
    }

    /**
     * Determine, whether a contact announces support for XEP-0374: OpenPGP for XMPP: Instant Messaging.
     * <p>
     * This is the case if one of the available resources of the contact does. If there is no available resource, for example
     * because the contact is offline or does not share its presence with us, then the JID of the contact itself is asked. For
     * users this means that their server responds, which does not know if the clients of the user support it. Hence
     * <code>false</code> does not mean that it is impossible to send encrypted messages to the contact. XEP-0374 § 2.1
     * recommends to give the user an option to do so no matter if the contact announces support.
     * </p>
     * <p>
     * This method sends a request to every resource whose features are not yet known, until one of them supports OX-IM. Use
     * {@link ServiceDiscoveryManager#supportsFeature(Jid, CharSequence)} with {@link #NAMESPACE_0} to ask a single resource.
     * </p>
     *
     * @param jid {@link BareJid} of the contact in question.
     * @return true if contact announces support, otherwise false.
     *
     * @throws XMPPException.XMPPErrorException if there is no available resource, and the contact responds with an error
     * @throws SmackException.NotConnectedException if we are not connected
     * @throws InterruptedException if the thread gets interrupted
     * @throws SmackException.NoResponseException if there is no response from one of the resources, and none of the others
     * announces support
     */
    public boolean contactSupportsOxInstantMessaging(BareJid jid)
            throws XMPPException.XMPPErrorException, SmackException.NotConnectedException, InterruptedException,
            SmackException.NoResponseException {
        ServiceDiscoveryManager serviceDiscoveryManager = ServiceDiscoveryManager.getInstanceFor(connection());

        List<Presence> presences = Roster.getInstanceFor(connection()).getAvailablePresences(jid);
        if (presences.isEmpty()) {
            return serviceDiscoveryManager.supportsFeature(jid, NAMESPACE_0);
        }

        SmackException.NoResponseException noResponseException = null;
        for (Presence presence : presences) {
            Jid resource = presence.getFrom();
            // A single client must not hide that the others support it.
            try {
                if (serviceDiscoveryManager.supportsFeature(resource, NAMESPACE_0)) {
                    return true;
                }
            } catch (XMPPException.XMPPErrorException e) {
                LOGGER.log(Level.FINE, resource + " refuses to tell its features", e);
            } catch (SmackException.NoResponseException e) {
                noResponseException = e;
            }
        }

        if (noResponseException != null) {
            throw noResponseException;
        }
        return false;
    }

    /**
     * Add an {@link OxMessageListener}. The listener gets notified about incoming {@link OpenPgpMessage}s which
     * contained an OX-IM message.
     * <p>
     * A listener that references the connection prevents that the connection is garbage collected. Use
     * {@link #removeOxMessageListener(OxMessageListener)} once it is no longer required.
     * </p>
     *
     * @param listener listener
     * @return true if the listener gets added, otherwise false.
     */
    public boolean addOxMessageListener(OxMessageListener listener) {
        return oxMessageListeners.add(listener);
    }

    /**
     * Remove an {@link OxMessageListener}. The listener will no longer be notified about OX-IM messages.
     *
     * @param listener listener
     * @return true, if the listener gets removed, otherwise false
     */
    public boolean removeOxMessageListener(OxMessageListener listener) {
        return oxMessageListeners.remove(listener);
    }

    /**
     * Send an OX message to a contact.
     * <p>
     * If the {@link org.jivesoftware.smackx.ox.crypto.PainlessOpenPgpProvider} is used, then the message will be encrypted to
     * all keys that are announced by the contact and that are trusted, except the ones that can not be used, for example because
     * they are expired or revoked. It is also signed with and encrypted to our key, which has to be trusted, too. Our other keys
     * are not used, unless the message is sent to ourselves. The keys of the contact are not updated by this method, see
     * {@link OpenPgpContact#updateKeys(XMPPConnection)}. Other providers may choose the keys differently.
     * </p>
     *
     * @param recipient the JID of the contact, who should be capable of OpenPGP for XMPP: Instant Messaging.
     * @param body message body.
     *
     * @throws InterruptedException if the thread is interrupted
     * @throws SmackException.NotConnectedException if we are not connected
     * @throws SmackException.NotLoggedInException if we are not logged in
     * @throws OpenPgpException if the contact or we have no trusted key that can be used, or if something goes wrong during
     * encryption
     * @throws IllegalStateException if no {@link OpenPgpProvider} is set.
     */
    public void sendOxMessage(EntityBareJid recipient, CharSequence body)
            throws InterruptedException, SmackException.NotConnectedException, SmackException.NotLoggedInException,
            OpenPgpException {
        MessageBuilder messageBuilder = connection()
                .getStanzaFactory()
                .buildMessageStanza()
                .ofType(Message.Type.chat)
                .to(recipient);

        Message.Body mBody = new Message.Body(null, body.toString());
        addOxMessage(messageBuilder, recipient, Collections.singletonList(mBody));

        ChatManager.getInstanceFor(connection()).chatWith(recipient).send(messageBuilder.build());
    }

    /**
     * Add an OX-IM message element to a message.
     *
     * @param messageBuilder a message builder.
     * @param recipient the JID of the recipient of the message
     * @param payload payload which will be encrypted and signed
     *
     * @throws SmackException.NotLoggedInException in case we are not logged in
     * @throws OpenPgpException in case something goes wrong during encryption
     * @throws IllegalStateException if no {@link OpenPgpProvider} is set.
     */
    public void addOxMessage(MessageBuilder messageBuilder, BareJid recipient, List<? extends XmlElement> payload)
            throws SmackException.NotLoggedInException, OpenPgpException {
        addOxMessage(messageBuilder, Collections.singleton(recipient), payload);
    }

    /**
     * Add an OX-IM message element to a message.
     *
     * @param messageBuilder message
     * @param recipients the JIDs of the recipients of the message
     * @param payload payload which will be encrypted and signed
     *
     * @throws SmackException.NotLoggedInException in case we are not logged in
     * @throws OpenPgpException in case something goes wrong during encryption
     * @throws IllegalStateException if no {@link OpenPgpProvider} is set.
     */
    public void addOxMessage(MessageBuilder messageBuilder, Set<? extends BareJid> recipients,
            List<? extends XmlElement> payload) throws SmackException.NotLoggedInException, OpenPgpException {
        messageBuilder.addExtension(signAndEncrypt(recipients, payload));

        // Set hints on message
        ExplicitMessageEncryptionElement.set(messageBuilder,
                ExplicitMessageEncryptionElement.ExplicitMessageEncryptionProtocol.openpgpV0);
        StoreHint.set(messageBuilder);
        setOXBodyHint(messageBuilder);
    }

    /**
     * Wrap some {@code payload} into a {@link SigncryptElement}, sign and encrypt it for {@code recipients} and ourselves. See
     * {@link #sendOxMessage(EntityBareJid, CharSequence)} on which keys are used.
     *
     * @param recipients the JIDs of the recipients of the message
     * @param payload payload which will be encrypted and signed
     *
     * @return encrypted and signed {@link OpenPgpElement}
     *
     * @throws SmackException.NotLoggedInException in case we are not logged in
     * @throws OpenPgpException in case encryption goes wrong
     * @throws IllegalStateException if no {@link OpenPgpProvider} is set.
     */
    public OpenPgpElement signAndEncrypt(Set<? extends BareJid> recipients, List<? extends XmlElement> payload)
            throws SmackException.NotLoggedInException, OpenPgpException {
        OpenPgpProvider provider = openPgpManager.getOpenPgpProvider();
        if (provider == null) {
            throw new IllegalStateException("No OpenPgpProvider set!");
        }
        BareJid ourJid = openPgpManager.getJidOrThrow();

        Set<Jid> jids = new HashSet<>(recipients);
        jids.add(ourJid);

        SigncryptElement signcryptElement = new SigncryptElement(jids, payload);
        byte[] content = signcryptElement.toXML().toString().getBytes(StandardCharsets.UTF_8);
        OpenPgpElement encrypted = provider.signAndEncrypt(content, ourJid, recipients);
        if (encrypted == null) {
            throw new OpenPgpException("The OpenPgpProvider returned null");
        }
        return encrypted;
    }

    /**
     * Manually decrypt and verify an {@link OpenPgpElement}.
     * <p>
     * The message has to be signed by a key of the sender. And it has to be addressed to us, unless the sender is our own
     * account, for example because this is a copy of a message that was sent by another client. Use
     * {@link OpenPgpManager#decryptOpenPgpElement(OpenPgpElement, BareJid)} if you want to process other messages. It
     * leaves those checks to the caller.
     * </p>
     *
     * @param element encrypted, signed {@link OpenPgpElement}.
     * @param sender the JID of the user who sent the message.
     *
     * @return decrypted, verified message
     *
     * @throws SmackException.NotLoggedInException In case we are not logged in (we need our jid to access our keys)
     * @throws OpenPgpException if the message can not be opened, is not a {@link SigncryptElement}, is not signed by the sender,
     * or is not addressed to us.
     * @throws IOException in case of an IO error
     * @throws XmlPullParserException in case that the content of the {@link OpenPgpElement} is not a valid
     * {@link OpenPgpContentElement} or broken XML.
     * @throws IllegalStateException if no {@link OpenPgpProvider} is set.
     */
    public OpenPgpMessage decryptAndVerify(OpenPgpElement element, BareJid sender)
            throws SmackException.NotLoggedInException, OpenPgpException, IOException, XmlPullParserException {

        OpenPgpMessage decrypted = openPgpManager.decryptOpenPgpElement(element, sender);
        if (decrypted.getState() != OpenPgpMessage.State.signcrypt) {
            throw new OpenPgpException("The message is not signed and encrypted, but its state is " + decrypted.getState());
        }
        if (!decrypted.isVerified()) {
            throw new OpenPgpException("The message is not signed by a key of " + sender);
        }

        BareJid ourJid = openPgpManager.getJidOrThrow();
        Set<? extends Jid> recipients = decrypted.getOpenPgpContentElement().getTo();
        if (!sender.equals(ourJid) && !containsBareJid(recipients, ourJid)) {
            throw new OpenPgpException("The signed recipients of the message do not contain " + ourJid);
        }

        return decrypted;
    }

    private static boolean containsBareJid(Set<? extends Jid> jids, BareJid bareJid) {
        for (Jid jid : jids) {
            if (jid.asBareJid().equals(bareJid)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Set a hint about the message being OX-IM encrypted as body of the message.
     *
     * @param message message
     */
    private static void setOXBodyHint(MessageBuilder message) {
        message.setBody("This message is encrypted using XEP-0374: OpenPGP for XMPP: Instant Messaging.");
    }

    private void signcryptElementReceivedListener(EntityBareJid sender, Message originalMessage,
                    SigncryptElement signcryptElement, OpenPgpMessage openPgpMessage) {
        for (OxMessageListener listener : oxMessageListeners) {
            try {
                listener.newIncomingOxMessage(sender, originalMessage, signcryptElement, openPgpMessage);
            } catch (RuntimeException e) {
                LOGGER.log(Level.WARNING, "An OxMessageListener threw an exception", e);
            }
        }
    }
}
