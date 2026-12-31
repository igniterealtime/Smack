/*
 *
 * Copyright 2018-2020 Paul Schaub, 2017-2020 Florian Schmaus.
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
package org.jivesoftware.smackx.ox;

import static org.jivesoftware.smackx.ox.util.OpenPgpPubSubUtil.PEP_NODE_PUBLIC_KEYS;
import static org.jivesoftware.smackx.ox.util.OpenPgpPubSubUtil.publishPublicKey;

import java.io.IOException;
import java.security.InvalidAlgorithmParameterException;
import java.security.NoSuchAlgorithmException;
import java.security.NoSuchProviderException;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.jivesoftware.smack.AsyncButOrdered;
import org.jivesoftware.smack.Manager;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPConnection;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.filter.AndFilter;
import org.jivesoftware.smack.filter.MessageTypeFilter;
import org.jivesoftware.smack.filter.StanzaExtensionFilter;
import org.jivesoftware.smack.filter.StanzaFilter;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.StanzaError;
import org.jivesoftware.smack.roster.Roster;
import org.jivesoftware.smack.util.stringencoder.Base64;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.caps.EntityCapsManager;
import org.jivesoftware.smackx.disco.ServiceDiscoveryManager;
import org.jivesoftware.smackx.ox.callback.backup.AskForBackupCodeCallback;
import org.jivesoftware.smackx.ox.callback.backup.SecretKeyBackupSelectionCallback;
import org.jivesoftware.smackx.ox.crypto.OpenPgpProvider;
import org.jivesoftware.smackx.ox.element.CryptElement;
import org.jivesoftware.smackx.ox.element.OpenPgpContentElement;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.element.PubkeyElement;
import org.jivesoftware.smackx.ox.element.PublicKeysListElement;
import org.jivesoftware.smackx.ox.element.SecretkeyElement;
import org.jivesoftware.smackx.ox.element.SignElement;
import org.jivesoftware.smackx.ox.element.SigncryptElement;
import org.jivesoftware.smackx.ox.exception.InvalidBackupCodeException;
import org.jivesoftware.smackx.ox.exception.MissingOpenPgpKeyException;
import org.jivesoftware.smackx.ox.exception.MissingUserIdOnKeyException;
import org.jivesoftware.smackx.ox.exception.NoBackupFoundException;
import org.jivesoftware.smackx.ox.exception.OpenPgpException;
import org.jivesoftware.smackx.ox.internal.OpenPgpKeyUtil;
import org.jivesoftware.smackx.ox.listener.CryptElementReceivedListener;
import org.jivesoftware.smackx.ox.listener.OpenPgpMessageFailedListener;
import org.jivesoftware.smackx.ox.listener.OpenPgpMessageFailedListener.Reason;
import org.jivesoftware.smackx.ox.listener.SignElementReceivedListener;
import org.jivesoftware.smackx.ox.listener.SigncryptElementReceivedListener;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpTrustStore;
import org.jivesoftware.smackx.ox.util.OpenPgpPubSubUtil;
import org.jivesoftware.smackx.ox.util.SecretKeyBackupHelper;
import org.jivesoftware.smackx.ox_im.OXInstantMessagingManager;
import org.jivesoftware.smackx.pep.PepEventListener;
import org.jivesoftware.smackx.pep.PepManager;
import org.jivesoftware.smackx.pubsub.LeafNode;
import org.jivesoftware.smackx.pubsub.PubSubException;
import org.jivesoftware.smackx.pubsub.PubSubFeature;

import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPPublicKeyRing;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.bouncycastle.openpgp.PGPSecretKeyRingCollection;
import org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.EntityBareJid;
import org.jxmpp.jid.EntityFullJid;
import org.jxmpp.jid.Jid;
import org.pgpainless.key.protection.SecretKeyRingProtector;

/**
 * Entry point for Smacks API for OpenPGP for XMPP.
 *
 * <h2>Setup</h2>
 *
 * In order to use OpenPGP for XMPP in Smack, just follow the following procedure.<br>
 * <br>
 * First, acquire an instance of the {@link OpenPgpManager} for your {@link XMPPConnection} using
 * {@link #getInstanceFor(XMPPConnection)}.
 *
 * <pre>
 * {@code
 * OpenPgpManager openPgpManager = OpenPgpManager.getInstanceFor(connection);
 * }
 * </pre>
 *
 * You also need an {@link OpenPgpProvider}, as well as an {@link OpenPgpStore}.
 * The provider must be registered using {@link #setOpenPgpProvider(OpenPgpProvider)}.
 *
 * <pre>
 * {@code
 * OpenPgpStore store = new FileBasedOpenPgpStore(storePath);
 * OpenPgpProvider provider = new PainlessOpenPgpProvider(store);
 * openPgpManager.setOpenPgpProvider(provider);
 * }
 * </pre>
 *
 * An application may also use its own {@link OpenPgpProvider}, which does not need to have a store. Sending and receiving messages
 * works without one. But the methods that manage keys, for example {@link #announceSupportAndPublish()} and
 * {@link #getOpenPgpContact(EntityBareJid)}, then throw an {@link IllegalStateException}. The following applies to providers with a
 * store.<br>
 * <br>
 * It is also advised to register a custom {@link SecretKeyRingProtector} using
 * {@link OpenPgpStore#setKeyRingProtector(SecretKeyRingProtector)} in order to be able to handle password protected
 * secret keys.<br>
 * <br>
 * Speaking of keys, you can now check, if you have any keys available in your {@link OpenPgpStore} by doing
 * {@link #hasSecretKeysAvailable()}.<br>
 * <br>
 * If you do, you can now announce support for OX and publish those keys using {@link #announceSupportAndPublish()}.<br>
 * <br>
 * Otherwise, you can either generate fresh keys using {@link #generateAndImportKeyPair(BareJid)},
 * or try to restore a secret key backup from your private PubSub node by doing
 * {@link #restoreSecretKeyServerBackup(AskForBackupCodeCallback)}.<br>
 * <br>
 * In any case you should still do an {@link #announceSupportAndPublish()} afterwards. Note that this method generates and
 * publishes a fresh key if there is none. If this is not desired, for example because there should already be a key, then
 * check first that {@link #getOurFingerprint()} does not return <code>null</code>.<br>
 * <br>
 * Contacts are represented by {@link OpenPgpContact}s in the context of OpenPGP for XMPP. You can get those by using
 * {@link #getOpenPgpContact(EntityBareJid)}. The main function of {@link OpenPgpContact}s is to bundle information
 * about the OpenPGP capabilities of a contact in one spot. The pendant to the {@link OpenPgpContact} is the
 * {@link OpenPgpSelf}, which encapsulates your own OpenPGP identity. Both classes can be used to acquire information
 * about the OpenPGP keys of a user.
 *
 * <h2>Updating the keys of contacts</h2>
 *
 * After {@link #announceSupportAndPublish()} was called, a change of the keys of a contact causes an event, and the changed
 * keys are fetched automatically. Those events are only sent by the servers of contacts whose presence we are subscribed to,
 * and only if entity capabilities are enabled, which is the default, see
 * {@link EntityCapsManager#disableEntityCaps()}. In all other cases, use {@link OpenPgpContact#updateKeys(XMPPConnection)}
 * to fetch the keys of a contact. The keys are also updated if a message is received that is signed with an unknown key, but
 * <em>not</em> before a message is sent.
 *
 * <h2>Received messages</h2>
 *
 * Messages of the type normal or chat which contain an {@link OpenPgpElement} are decrypted and verified automatically. A
 * signed message is ignored, unless it is signed by a key of the sender and we are one of its signed recipients. The trust
 * state of the key does not matter, see {@link OpenPgpContact#distrust(OpenPgpFingerprint)}. Everything else, for example
 * messages of a group chat, carbon copies, and messages of an archive, is not processed. Use
 * {@link #decryptOpenPgpElement(OpenPgpElement, BareJid)} in this case, or
 * {@link OXInstantMessagingManager#decryptAndVerify(OpenPgpElement, BareJid)}, which also checks the signature and
 * the recipients.<br>
 * <br>
 * Use {@link #addOpenPgpMessageFailedListener(OpenPgpMessageFailedListener)} to get notified about the messages that are ignored,
 * for example because they can not be decrypted.
 *
 * <h2>Elements</h2>
 *
 * OpenPGP for XMPP defines multiple different element classes which contain the users messages.
 * The outermost element is the {@link OpenPgpElement}, which contains an OpenPGP encrypted content element.
 *
 * The content can be either a {@link SignElement}, {@link CryptElement} or {@link SigncryptElement}, depending on the use-case.
 * Those content elements contain the actual payload. If an {@link OpenPgpElement} is decrypted, it will be returned in
 * form of an {@link OpenPgpMessage}, which represents the decrypted message and its verified signatures.
 *
 * @see <a href="https://xmpp.org/extensions/xep-0373.html">
 *     XEP-0373: OpenPGP for XMPP</a>
 */
public final class OpenPgpManager extends Manager {

    private static final Logger LOGGER = Logger.getLogger(OpenPgpManager.class.getName());

    private static final StanzaFilter INCOMING_MESSAGE_FILTER = new AndFilter(MessageTypeFilter.NORMAL_OR_CHAT,
                    new StanzaExtensionFilter(OpenPgpElement.ELEMENT, OpenPgpElement.NAMESPACE));

    /**
     * Map of instances.
     */
    private static final Map<XMPPConnection, OpenPgpManager> INSTANCES = new WeakHashMap<>();

    /**
     * {@link OpenPgpProvider} responsible for processing keys, encrypting and decrypting messages and so on.
     */
    private volatile OpenPgpProvider provider;

    private final PepManager pepManager;

    /**
     * Used to pass the messages of a contact to the listeners in the order they were received.
     */
    private final AsyncButOrdered<BareJid> asyncButOrdered = new AsyncButOrdered<>();

    private final Set<SigncryptElementReceivedListener> signcryptElementReceivedListeners = new CopyOnWriteArraySet<>();
    private final Set<SignElementReceivedListener> signElementReceivedListeners = new CopyOnWriteArraySet<>();
    private final Set<CryptElementReceivedListener> cryptElementReceivedListeners = new CopyOnWriteArraySet<>();
    private final Set<OpenPgpMessageFailedListener> messageFailedListeners = new CopyOnWriteArraySet<>();

    private final PepEventListener<PublicKeysListElement> pepPublicKeyListElementListener = new PublicKeysListener();

    /**
     * Private constructor to avoid instantiation without putting the object into {@code INSTANCES}.
     *
     * @param connection xmpp connection.
     */
    private OpenPgpManager(XMPPConnection connection) {
        super(connection);
        // Do not use ChatManager for this, as it ignores messages without a body. XEP-0373 does not require one.
        connection.addSyncStanzaListener(stanza -> incomingMessageListener((Message) stanza), INCOMING_MESSAGE_FILTER);
        pepManager = PepManager.getInstanceFor(connection);
    }

    /**
     * Get the instance of the {@link OpenPgpManager} which belongs to the {@code connection}.
     *
     * @param connection xmpp connection.
     * @return instance of the manager.
     */
    public static synchronized OpenPgpManager getInstanceFor(XMPPConnection connection) {
        OpenPgpManager manager = INSTANCES.get(connection);
        if (manager == null) {
            manager = new OpenPgpManager(connection);
            INSTANCES.put(connection, manager);
        }
        return manager;
    }

    /**
     * Return our own {@link BareJid}.
     *
     * @return our bareJid
     *
     * @throws SmackException.NotLoggedInException in case our connection is not logged in, which means our BareJid is unknown.
     */
    public BareJid getJidOrThrow() throws SmackException.NotLoggedInException {
        throwIfNotAuthenticated();
        return connection().getUser().asEntityBareJidOrThrow();
    }

    /**
     * Set the {@link OpenPgpProvider} which will be used to process incoming OpenPGP elements,
     * as well as to execute cryptographic operations.
     * <p>
     * The previous provider is still used for the messages that were received before.
     * </p>
     *
     * @param provider OpenPgpProvider.
     */
    public void setOpenPgpProvider(OpenPgpProvider provider) {
        this.provider = provider;
    }

    public OpenPgpProvider getOpenPgpProvider() {
        return provider;
    }

    /**
     * Get our OpenPGP self.
     *
     * @return our own OpenPGP identity.
     * @throws SmackException.NotLoggedInException if we are not logged in
     */
    public OpenPgpSelf getOpenPgpSelf() throws SmackException.NotLoggedInException {
        OpenPgpStore store = getStoreOrThrow();
        return new OpenPgpSelf(getJidOrThrow(), store);
    }

    /**
     * Generate a fresh OpenPGP key pair, given we don't have one already.
     * Publish the public key to the Public Key Node and update the Public Key Metadata Node with our keys fingerprint.
     * If the published version of our key differs from the one in the store, for example because another client changed it,
     * then both are merged first. Nothing is published if our contacts already have access to this version of the key.
     * Lastly register a {@link PepEventListener} which listens for updates to Public Key Metadata Nodes. The servers only
     * send them for contacts whose presence we are subscribed to, and only if entity capabilities are enabled. Use
     * {@link OpenPgpContact#updateKeys(XMPPConnection)} to update the keys of other contacts.
     *
     * @throws NoSuchAlgorithmException if we are missing an algorithm to generate a fresh key pair.
     * @throws NoSuchProviderException if we are missing a suitable {@link java.security.Provider}.
     * @throws InterruptedException if the thread gets interrupted.
     * @throws PubSubException.NotALeafNodeException if one of the PubSub nodes is not a {@link LeafNode}.
     * @throws XMPPException.XMPPErrorException in case of an XMPP protocol error.
     * @throws SmackException.NotConnectedException if we are not connected.
     * @throws SmackException.NoResponseException if the server doesn't respond.
     * @throws IOException IO is dangerous.
     * @throws InvalidAlgorithmParameterException if illegal algorithm parameters are used for key generation.
     * @throws SmackException.NotLoggedInException if we are not logged in.
     * @throws PGPException if something goes wrong during key loading/generating
     */
    @SuppressWarnings("JavaUtilDate")
    public void announceSupportAndPublish()
            throws NoSuchAlgorithmException, NoSuchProviderException, InterruptedException,
            PubSubException.NotALeafNodeException, XMPPException.XMPPErrorException,
            SmackException.NotConnectedException, SmackException.NoResponseException, IOException,
            InvalidAlgorithmParameterException, SmackException.NotLoggedInException, PGPException {
        // The application may replace the provider in the meantime. Do not use the keys of two different stores.
        final OpenPgpStore store = getStoreOrThrow();
        final BareJid ourJid = getJidOrThrow();
        final OpenPgpSelf self = new OpenPgpSelf(ourJid, store);

        OpenPgpV4Fingerprint primaryFingerprint = self.getSigningKeyFingerprint();

        if (primaryFingerprint == null) {
            primaryFingerprint = generateAndImportKeyPair(store, ourJid);
        }

        // Create <pubkey/> element
        PubkeyElement pubkeyElement;
        try {
            OpenPgpV4Fingerprint mergedFingerprint;
            do {
                mergedFingerprint = primaryFingerprint;
                importPublicPartOfSecretKey(store, ourJid, mergedFingerprint);
                importPublishedPublicKey(store, ourJid, mergedFingerprint);
                // The key may have been revoked by another client. Then another one of our keys is used, if there is one.
                primaryFingerprint = self.getSigningKeyFingerprint();
            } while (!mergedFingerprint.equals(primaryFingerprint));

            if (!self.hasUsableSigningKey()) {
                // Publish it nevertheless, as the contacts have to get to know that it is revoked.
                LOGGER.warning("The OpenPGP key " + primaryFingerprint + " can not be used to sign");
            }

            pubkeyElement = createPubkeyElement(store, ourJid, primaryFingerprint, new Date());
        } catch (MissingOpenPgpKeyException | MissingUserIdOnKeyException e) {
            throw new PGPException("Cannot publish our public key", e);
        }

        // publish it
        publishPublicKey(pepManager, pubkeyElement, primaryFingerprint);

        // Subscribe to public key changes. This also announces the required feature.
        pepManager.addPepEventListener(PEP_NODE_PUBLIC_KEYS, PublicKeysListElement.class, pepPublicKeyListElementListener);
    }

    /**
     * Generate a fresh OpenPGP key pair and import it. The key is marked as trusted. If we already have a key, then this
     * adds another one.
     * <p>
     * See {@link #generateKeyRing(BareJid)} for the properties of the key. In particular, it expires after five years. In
     * order to extend this, change the secret key with {@link org.pgpainless.PGPainless#modifyKeyRing(PGPSecretKeyRing)},
     * import the result with {@link OpenPgpStore#importSecretKey(BareJid, PGPSecretKeyRing)}, and publish it with
     * {@link #announceSupportAndPublish()}.
     * </p>
     *
     * @param ourJid our {@link BareJid}.
     * @return {@link OpenPgpV4Fingerprint} of the generated key.
     * @throws NoSuchAlgorithmException if the JVM doesn't support one of the used algorithms.
     * @throws InvalidAlgorithmParameterException if the used algorithm parameters are invalid.
     * @throws NoSuchProviderException if we are missing a cryptographic provider.
     * @throws PGPException PGP is brittle.
     * @throws IOException IO is dangerous.
     */
    public OpenPgpV4Fingerprint generateAndImportKeyPair(BareJid ourJid)
            throws NoSuchAlgorithmException, InvalidAlgorithmParameterException, NoSuchProviderException,
            PGPException, IOException {

        return generateAndImportKeyPair(getStoreOrThrow(), ourJid);
    }

    private static OpenPgpV4Fingerprint generateAndImportKeyPair(OpenPgpStore store, BareJid ourJid)
            throws NoSuchAlgorithmException, InvalidAlgorithmParameterException, NoSuchProviderException,
            PGPException, IOException {
        PGPSecretKeyRing keys = store.generateKeyRing(ourJid);
        importKeyRing(store, ourJid, keys);

        OpenPgpV4Fingerprint fingerprint = OpenPgpKeyUtil.getFingerprint(keys);

        store.setTrust(ourJid, fingerprint, OpenPgpTrustStore.Trust.trusted);

        return fingerprint;
    }

    /**
     * Generate a fresh OpenPGP key pair, but do not import it. This invokes {@link OpenPgpStore#generateKeyRing(BareJid)}.
     * <p>
     * Unless the store does something else, the key has a single User ID, which contains our JID, it expires after five
     * years, and it is not protected with a passphrase. Generate the key with PGPainless and import it into the store, if you
     * need a key with other properties.
     * </p>
     *
     * @param ourJid our {@link BareJid}.
     * @return the generated key.
     * @throws PGPException PGP is brittle.
     * @throws NoSuchAlgorithmException if the JVM doesn't support one of the used algorithms.
     * @throws NoSuchProviderException if we are missing a cryptographic provider.
     * @throws InvalidAlgorithmParameterException if the used algorithm parameters are invalid.
     */
    public PGPSecretKeyRing generateKeyRing(BareJid ourJid)
            throws PGPException, NoSuchAlgorithmException, NoSuchProviderException, InvalidAlgorithmParameterException {
        return getStoreOrThrow().generateKeyRing(ourJid);
    }

    private static void importKeyRing(OpenPgpStore store, BareJid ourJid, PGPSecretKeyRing secretKeys)
            throws IOException, PGPException {
        try {
            store.importSecretKey(ourJid, secretKeys);
            store.importPublicKey(ourJid, secretKeys.toCertificate());
        } catch (MissingUserIdOnKeyException e) {
            // This should never throw, since we set our jid literally one line above this comment.
            throw new AssertionError(e);
        }
    }

    /**
     * Import the public part of our secret key. It is missing, or lacks the latest changes, if only the secret key was
     * imported.
     *
     * @param store the store with our keys.
     * @param ourJid our {@link BareJid}.
     * @param fingerprint the fingerprint of our key.
     * @throws IOException IO is dangerous.
     * @throws PGPException PGP is brittle.
     * @throws MissingUserIdOnKeyException if the key has no valid User ID with our JID.
     */
    private static void importPublicPartOfSecretKey(OpenPgpStore store, BareJid ourJid, OpenPgpV4Fingerprint fingerprint)
            throws IOException, PGPException, MissingUserIdOnKeyException {
        PGPSecretKeyRing secretKeys = store.getSecretKeyRing(ourJid, fingerprint);
        if (secretKeys != null) {
            store.importPublicKey(ourJid, secretKeys.toCertificate());
        }
    }

    /**
     * Merge the published version of our key with the one in the store. Otherwise we would not know, for example, that our
     * key was revoked by another client.
     *
     * @param store the store with our keys.
     * @param ourJid our {@link BareJid}.
     * @param fingerprint the fingerprint of our key.
     * @throws InterruptedException if the thread gets interrupted.
     * @throws PubSubException.NotALeafNodeException if the node of the key is not a {@link LeafNode}.
     * @throws SmackException.NotConnectedException if we are not connected.
     * @throws SmackException.NoResponseException if the server doesn't respond.
     * @throws XMPPException.XMPPErrorException if the server returned an error, unless the key is not yet published.
     * @throws IOException if the key can not be stored.
     */
    private void importPublishedPublicKey(OpenPgpStore store, BareJid ourJid, OpenPgpV4Fingerprint fingerprint)
            throws InterruptedException, PubSubException.NotALeafNodeException, SmackException.NotConnectedException,
            SmackException.NoResponseException, XMPPException.XMPPErrorException, IOException {
        PubkeyElement publishedKey;
        try {
            publishedKey = OpenPgpPubSubUtil.fetchPubkey(connection(), ourJid, fingerprint);
        } catch (PubSubException.NotAPubSubNodeException e) {
            LOGGER.log(Level.FINE, "Our key " + fingerprint + " is not yet published", e);
            return;
        } catch (XMPPException.XMPPErrorException e) {
            if (e.getStanzaError().getCondition() != StanzaError.Condition.item_not_found) {
                // There may be a published version, but we do not know it.
                throw e;
            }
            LOGGER.log(Level.FINE, "Our key " + fingerprint + " is not yet published", e);
            return;
        }
        if (publishedKey == null) {
            return;
        }

        PGPPublicKeyRing publicKeys;
        try {
            publicKeys = new PGPPublicKeyRing(Base64.decode(publishedKey.getDataElement().getB64Data()),
                    new BcKeyFingerprintCalculator());
            if (!fingerprint.equals(OpenPgpKeyUtil.getFingerprint(publicKeys))) {
                LOGGER.log(Level.FINE, "The node of our key " + fingerprint + " contains another key");
                return;
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.log(Level.FINE, "Our published key " + fingerprint + " is malformed", e);
            return;
        }

        try {
            store.importPublicKey(ourJid, publicKeys);
        } catch (PGPException | MissingUserIdOnKeyException | RuntimeException e) {
            LOGGER.log(Level.FINE, "Our published key " + fingerprint + " can not be imported", e);
        }
    }

    /**
     * Return the upper-case hex encoded OpenPGP v4 fingerprint of our key pair.
     *
     * @return fingerprint.
     * @throws SmackException.NotLoggedInException in case we are not logged in.
     * @throws IOException IO is dangerous.
     * @throws PGPException PGP is brittle.
     */
    public OpenPgpV4Fingerprint getOurFingerprint()
            throws SmackException.NotLoggedInException, IOException, PGPException {
        return getOpenPgpSelf().getSigningKeyFingerprint();
    }

    /**
     * Return an OpenPGP capable contact.
     * This object can be used as an entry point to OpenPGP related API.
     *
     * @param jid {@link BareJid} of the contact.
     * @return {@link OpenPgpContact}.
     */
    public OpenPgpContact getOpenPgpContact(EntityBareJid jid) {
        return getStoreOrThrow().getOpenPgpContact(jid);
    }

    /**
     * Return true, if we have a secret key available, otherwise false.
     *
     * @return true if secret key available
     *
     * @throws SmackException.NotLoggedInException If we are not logged in (we need to know our jid in order to look up
     * our keys in the key store.
     * @throws PGPException in case the keys in the store are damaged somehow.
     * @throws IOException IO is dangerous.
     */
    public boolean hasSecretKeysAvailable() throws SmackException.NotLoggedInException, PGPException, IOException {
        return getOpenPgpSelf().hasSecretKeyAvailable();
    }

    /**
     * Determine, if we can sync secret keys using private PEP nodes as described in the XEP.
     * Requirements on the server side are support for PEP and support for the whitelist access model of PubSub.
     *
     * @see <a href="https://xmpp.org/extensions/xep-0373.html#synchro-pep">XEP-0373 §5</a>
     *
     * @param connection XMPP connection
     * @return true, if the server supports secret key backups, otherwise false.
     * @throws XMPPException.XMPPErrorException in case of an XMPP protocol error.
     * @throws SmackException.NotConnectedException if we are not connected.
     * @throws InterruptedException if the thread is interrupted.
     * @throws SmackException.NoResponseException if the server doesn't respond.
     */
    public static boolean serverSupportsSecretKeyBackups(XMPPConnection connection)
            throws XMPPException.XMPPErrorException, SmackException.NotConnectedException, InterruptedException,
            SmackException.NoResponseException {
        return ServiceDiscoveryManager.getInstanceFor(connection)
                .serverSupportsFeature(PubSubFeature.access_whitelist.toString());
    }

    /**
     * Remove the metadata listener. This method is mainly used in tests.
     */
    public void stopMetadataListener() {
        pepManager.removePepEventListener(pepPublicKeyListElementListener);
    }

    /**
     * Upload the encrypted secret key to a private PEP node.
     *
     * @see <a href="https://xmpp.org/extensions/xep-0373.html#synchro-pep">XEP-0373 §5</a>
     *
     * @param selectKeyCallback callback, which will receive the users choice of which keys will be backed up.
     * @return secret key passphrase used to encrypt the backup.
     *
     * @throws InterruptedException if the thread is interrupted.
     * @throws PubSubException.NotALeafNodeException if the private node is not a {@link LeafNode}.
     * @throws XMPPException.XMPPErrorException in case of an XMPP protocol error.
     * @throws SmackException.NotConnectedException if we are not connected.
     * @throws SmackException.NoResponseException if the server doesn't respond.
     * @throws SmackException.NotLoggedInException if we are not logged in.
     * @throws IOException IO is dangerous.
     * @throws SmackException.FeatureNotSupportedException if the server doesn't support the PubSub whitelist access model.
     * @throws PGPException PGP is brittle
     * @throws MissingOpenPgpKeyException in case we have no OpenPGP key pair to back up, or none was selected. An existing
     * backup is not changed in this case.
     */
    public OpenPgpSecretKeyBackupPassphrase backupSecretKeyToServer(SecretKeyBackupSelectionCallback selectKeyCallback)
            throws InterruptedException, PubSubException.NotALeafNodeException,
            XMPPException.XMPPErrorException, SmackException.NotConnectedException, SmackException.NoResponseException,
            SmackException.NotLoggedInException, IOException,
            SmackException.FeatureNotSupportedException, PGPException, MissingOpenPgpKeyException {
        OpenPgpSecretKeyBackupPassphrase passphrase = SecretKeyBackupHelper.generateBackupPassword();
        backupSecretKeyToServer(selectKeyCallback, passphrase);
        return passphrase;
    }

    /**
     * Upload the encrypted secret key to a private PEP node.
     * The backup is encrypted using the provided secret key passphrase.
     *
     * @see <a href="https://xmpp.org/extensions/xep-0373.html#synchro-pep">XEP-0373 §5</a>
     *
     * @param selectKeyCallback callback, which will receive the users choice of which keys will be backed up.
     * @param passphrase secret key passphrase
     *
     * @throws InterruptedException if the thread is interrupted.
     * @throws PubSubException.NotALeafNodeException if the private node is not a {@link LeafNode}.
     * @throws XMPPException.XMPPErrorException in case of an XMPP protocol error.
     * @throws SmackException.NotConnectedException if we are not connected.
     * @throws SmackException.NoResponseException if the server doesn't respond.
     * @throws SmackException.NotLoggedInException if we are not logged in.
     * @throws IOException IO is dangerous.
     * @throws SmackException.FeatureNotSupportedException if the server doesn't support the PubSub whitelist access model.
     * @throws PGPException PGP is brittle
     * @throws MissingOpenPgpKeyException in case we have no OpenPGP key pair to back up, or none was selected. An existing
     * backup is not changed in this case.
     */
    public void backupSecretKeyToServer(SecretKeyBackupSelectionCallback selectKeyCallback,
                                        OpenPgpSecretKeyBackupPassphrase passphrase)
            throws InterruptedException, PubSubException.NotALeafNodeException,
            XMPPException.XMPPErrorException, SmackException.NotConnectedException, SmackException.NoResponseException,
            SmackException.NotLoggedInException, IOException,
            SmackException.FeatureNotSupportedException, PGPException, MissingOpenPgpKeyException {
        OpenPgpStore store = getStoreOrThrow();
        throwIfNotAuthenticated();

        BareJid ownJid = connection().getUser().asBareJid();

        PGPSecretKeyRingCollection secretKeyRings = store.getSecretKeysOf(ownJid);

        if (secretKeyRings == null || !secretKeyRings.iterator().hasNext()) {
            throw new MissingOpenPgpKeyException(ownJid);
        }

        Set<OpenPgpV4Fingerprint> availableKeyPairs = new HashSet<>();
        for (PGPSecretKeyRing ring : secretKeyRings) {
            availableKeyPairs.add(OpenPgpKeyUtil.getFingerprint(ring));
        }

        Set<OpenPgpV4Fingerprint> selectedKeyPairs = selectKeyCallback.selectKeysToBackup(availableKeyPairs);
        if (selectedKeyPairs == null || selectedKeyPairs.isEmpty()) {
            // Do not replace an existing backup with an empty one.
            throw new MissingOpenPgpKeyException(ownJid);
        }

        SecretkeyElement secretKey = SecretKeyBackupHelper.createSecretkeyElement(store, ownJid, selectedKeyPairs, passphrase);

        OpenPgpPubSubUtil.depositSecretKey(connection(), secretKey);
    }

    /**
     * Delete the private {@link LeafNode} containing our secret key backup.
     *
     * @throws XMPPException.XMPPErrorException in case of an XMPP protocol error.
     * @throws SmackException.NotConnectedException if we are not connected.
     * @throws InterruptedException if the thread gets interrupted.
     * @throws SmackException.NoResponseException if the server doesn't respond.
     * @throws SmackException.NotLoggedInException if we are not logged in.
     */
    public void deleteSecretKeyServerBackup()
            throws XMPPException.XMPPErrorException, SmackException.NotConnectedException, InterruptedException,
            SmackException.NoResponseException, SmackException.NotLoggedInException {
        throwIfNotAuthenticated();
        OpenPgpPubSubUtil.deleteSecretKeyNode(pepManager);
    }

    /**
     * Fetch a secret key backup from the server and restore all secret keys from it. The restored keys are marked as trusted.
     * A key that can not be imported is skipped, as long as there is another one.
     *
     * @param codeCallback callback for prompting the user to provide the secret backup code.
     * @return the fingerprints of all restored keys, never empty. Use {@link #getOurFingerprint()} to get the key that is used to
     * sign.
     *
     * @throws InterruptedException if the thread gets interrupted.
     * @throws PubSubException.NotALeafNodeException if the private node is not a {@link LeafNode}.
     * @throws XMPPException.XMPPErrorException in case of an XMPP protocol error.
     * @throws SmackException.NotConnectedException if we are not connected.
     * @throws SmackException.NoResponseException if the server doesn't respond.
     * @throws InvalidBackupCodeException if the user-provided backup code is invalid.
     * @throws SmackException.NotLoggedInException if we are not logged in
     * @throws IOException IO is dangerous
     * @throws MissingUserIdOnKeyException if the keys that are to be imported are missing a user-id with our jid
     * @throws NoBackupFoundException if no secret key backup has been found
     * @throws PGPException in case the restored secret key is damaged.
     */
    public List<OpenPgpV4Fingerprint> restoreSecretKeyServerBackup(AskForBackupCodeCallback codeCallback)
            throws InterruptedException, PubSubException.NotALeafNodeException, XMPPException.XMPPErrorException,
            SmackException.NotConnectedException, SmackException.NoResponseException,
            InvalidBackupCodeException, SmackException.NotLoggedInException, IOException, MissingUserIdOnKeyException,
            NoBackupFoundException, PGPException {
        final OpenPgpStore store = getStoreOrThrow();
        final BareJid ownJid = getJidOrThrow();
        SecretkeyElement backup = OpenPgpPubSubUtil.fetchSecretKey(pepManager);
        if (backup == null) {
            throw new NoBackupFoundException();
        }

        OpenPgpSecretKeyBackupPassphrase backupCode = codeCallback.askForBackupCode();

        List<OpenPgpV4Fingerprint> restoredKeys = new ArrayList<>();
        Iterator<PGPSecretKeyRing> iterator = SecretKeyBackupHelper.restoreSecretKeyBackups(backup, backupCode).iterator();
        while (iterator.hasNext()) {
            PGPSecretKeyRing secretKeys = iterator.next();
            try {
                store.importSecretKey(ownJid, secretKeys);
                store.importPublicKey(ownJid, secretKeys.toCertificate());
            } catch (MissingUserIdOnKeyException | PGPException e) {
                if (restoredKeys.isEmpty() && !iterator.hasNext()) {
                    throw e;
                }
                LOGGER.log(Level.WARNING, "Could not restore the key " + Long.toHexString(secretKeys.getPublicKey().getKeyID())
                        + " from the backup", e);
                continue;
            }

            // Only create the fingerprint once the key was imported, as the import checks the version of the key.
            OpenPgpV4Fingerprint fingerprint = OpenPgpKeyUtil.getFingerprint(secretKeys);
            store.setTrust(ownJid, fingerprint, OpenPgpTrustStore.Trust.trusted);
            restoredKeys.add(fingerprint);
        }

        return restoredKeys;
    }

    /*
    Private stuff.
     */

    /**
     * Updates the keys of a contact if the contact, or another client of our account, changes the list of its public keys.
     */
    private final class PublicKeysListener implements PepEventListener<PublicKeysListElement> {

        @Override
        public void onPepEvent(EntityBareJid from, PublicKeysListElement listElement, String id, Message carrierMessage) {
            processPublicKeysListEvent(from, listElement);
        }

        @Override
        public void onPepEventWithoutPayload(EntityBareJid from, String id, Message carrierMessage) {
            processPublicKeysListEvent(from, null);
        }
    }

    /**
     * Process an event of the node with the list of public keys.
     *
     * @param from the owner of the node.
     * @param listElement the list of public keys, or <code>null</code> if it was not part of the event and has to be fetched.
     */
    private void processPublicKeysListEvent(EntityBareJid from, PublicKeysListElement listElement) {
        final OpenPgpProvider provider = this.provider;
        if (provider == null) {
            LOGGER.fine("Ignoring key list event of " + from + ", since no OpenPgpProvider is set");
            return;
        }

        try {
            OpenPgpStore store = provider.getStore();
            if (store == null) {
                LOGGER.fine("Ignoring key list event of " + from + ", since the OpenPgpProvider has no OpenPgpStore");
                return;
            }

            if (!shouldProcessKeyListEventOf(from, store)) {
                LOGGER.fine("Ignoring key list event of " + from + ", since it is not one of our contacts");
                return;
            }

            OpenPgpContact contact = store.getOpenPgpContact(from);
            if (listElement != null) {
                contact.updateKeys(connection(), listElement);
            } else {
                contact.updateKeys(connection());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOGGER.log(Level.FINE, "Interrupted while updating the keys of " + from, e);
        } catch (SmackException.NotConnectedException | SmackException.NoResponseException
                | XMPPException.XMPPErrorException | PubSubException.NotALeafNodeException
                | PubSubException.NotAPubSubNodeException | IOException | PGPException e) {
            LOGGER.log(Level.FINE, "Could not update the keys of " + from, e);
        } catch (RuntimeException e) {
            // The provider, the store and its contacts may be implemented by the application. PepManager would not notify the
            // remaining listeners.
            LOGGER.log(Level.WARNING, "Could not update the keys of " + from, e);
        }
    }

    /**
     * Check if an event is from our own account or from a contact. Usually only those send events to us, see
     * XEP-0163 § 4.1, but every server is able to do so. Processing an event stores the list and requests all keys in it.
     *
     * @param from the sender of the event.
     * @param store the store with the already known keys.
     * @return <code>true</code> if the event should be processed.
     * @throws IOException if the store can not be read.
     * @throws PGPException if the keys in the store can not be read.
     */
    private boolean shouldProcessKeyListEventOf(BareJid from, OpenPgpStore store) throws IOException, PGPException {
        XMPPConnection connection = connection();
        EntityFullJid ourJid = connection.getUser();
        if (ourJid != null && from.equals(ourJid.asBareJid())) {
            return true;
        }

        // The events arrive right after the initial presence was sent, when the roster may not have been processed yet. And
        // the application may not load the roster at all.
        Roster roster = Roster.getInstanceFor(connection);
        if (!roster.isLoaded() || roster.iAmSubscribedTo(from)) {
            return true;
        }

        return store.getPublicKeysOf(from) != null || !store.getAnnouncedFingerprintsOf(from).isEmpty();
    }

    /**
     * Decrypt and or verify an {@link OpenPgpElement} and return the decrypted {@link OpenPgpMessage}.
     * <p>
     * This method also returns messages which are not signed by the sender, or are addressed to someone else. It is up to the
     * caller to check {@link OpenPgpMessage#isVerified()} and {@link OpenPgpContentElement#isAddressedTo(Jid)}.
     * </p>
     *
     * @param element {@link OpenPgpElement} containing the message.
     * @param sender the JID of the user who sent the message.
     *
     * @return decrypted and/or verified message
     *
     * @throws SmackException.NotLoggedInException in case we aren't logged in (we need to know our jid)
     * @throws OpenPgpException if the message can not be opened.
     * @throws IllegalStateException if no {@link OpenPgpProvider} is set.
     */
    public OpenPgpMessage decryptOpenPgpElement(OpenPgpElement element, BareJid sender)
            throws SmackException.NotLoggedInException, OpenPgpException {
        XMPPConnection connection = getAuthenticatedConnectionOrThrow();
        OpenPgpProvider provider = this.provider;
        if (provider == null) {
            throw new IllegalStateException("No OpenPgpProvider set!");
        }
        OpenPgpMessage decrypted = provider.decryptAndOrVerify(
                        new OpenPgpDecryptionRequest(connection, null, element, sender, getJidOrThrow(), null));
        if (decrypted == null) {
            throw new OpenPgpException("The OpenPgpProvider returned null");
        }
        return decrypted;
    }

    private void incomingMessageListener(final Message message) {
        final EntityBareJid from = message.getFrom() != null ? message.getFrom().asEntityBareJidIfPossible() : null;
        if (from == null) {
            // Only users have OpenPGP keys.
            return;
        }
        final OpenPgpElement element = message.getExtension(OpenPgpElement.class);
        // The application may replace the provider while messages are waiting.
        final OpenPgpProvider provider = this.provider;
        if (provider == null) {
            asyncButOrdered.performAsyncButOrdered(from,
                            () -> reportFailure(from, message, Reason.NO_PROVIDER, null, null));
            return;
        }

        // Determine our JID now, and not once it is the turn of this message. Otherwise all messages that are waiting would
        // get lost if the connection is lost.
        // Do not require that we are logged in. If a stream is resumed, then the server sends the missed messages right away,
        // and they may be processed before the login is finished.
        final XMPPConnection connection = connection();
        final EntityFullJid ourJid = connection.getUser();
        if (ourJid == null) {
            asyncButOrdered.performAsyncButOrdered(from,
                            () -> reportFailure(from, message, Reason.OWN_JID_UNKNOWN, null, null));
            return;
        }
        // The request also records when the message was received.
        final OpenPgpDecryptionRequest request = new OpenPgpDecryptionRequest(connection, message, element, from,
                        ourJid.asBareJid(), null);
        asyncButOrdered.performAsyncButOrdered(from, () -> processOpenPgpElement(provider, from, request));
    }

    private void processOpenPgpElement(OpenPgpProvider provider, EntityBareJid from, OpenPgpDecryptionRequest request) {
        final Message message = request.getMessage();

        final OpenPgpMessage decrypted;
        try {
            decrypted = provider.decryptAndOrVerify(request);
        } catch (OpenPgpException e) {
            reportFailure(from, message, Reason.DECRYPTION_FAILED, null, e);
            return;
        } catch (RuntimeException e) {
            reportFailure(from, message, Reason.PROVIDER_ERROR, null, e);
            return;
        }
        if (decrypted == null) {
            reportFailure(from, message, Reason.PROVIDER_ERROR, null, null);
            return;
        }

        // The provider only returns the signatures that were made by a key of the sender. Note that the state is also
        // signcrypt or sign if the message was signed by someone else. Check this first, so that the content is only parsed if
        // it is from the sender.
        final boolean isSigned = decrypted.getState() != OpenPgpMessage.State.crypt;
        if (isSigned && !decrypted.isVerified()) {
            reportFailure(from, message, Reason.NOT_SIGNED_BY_SENDER, decrypted, null);
            return;
        }

        final OpenPgpContentElement contentElement;
        try {
            contentElement = decrypted.getOpenPgpContentElement();
        } catch (OpenPgpMessage.ContentMismatchException e) {
            reportFailure(from, message, Reason.CONTENT_DOES_NOT_MATCH_STATE, decrypted, e);
            return;
        } catch (XmlPullParserException | IOException e) {
            reportFailure(from, message, Reason.INVALID_CONTENT, decrypted, e);
            return;
        }

        if (isSigned && !isAddressedToUs(message, request.getOwnJid(), contentElement)) {
            reportFailure(from, message, Reason.NOT_ADDRESSED_TO_US, decrypted, null);
            return;
        }

        boolean hasListener = false;
        if (contentElement instanceof SigncryptElement) {
            for (SigncryptElementReceivedListener l : signcryptElementReceivedListeners) {
                hasListener = true;
                notifyListener(() -> l.signcryptElementReceived(from, message, (SigncryptElement) contentElement,
                        decrypted));
            }
        } else if (contentElement instanceof SignElement) {
            for (SignElementReceivedListener l : signElementReceivedListeners) {
                hasListener = true;
                notifyListener(() -> l.signElementReceived(from, message, (SignElement) contentElement,
                        decrypted));
            }
        } else if (contentElement instanceof CryptElement) {
            for (CryptElementReceivedListener l : cryptElementReceivedListeners) {
                hasListener = true;
                notifyListener(() -> l.cryptElementReceived(from, message, (CryptElement) contentElement,
                        decrypted));
            }
        } else {
            throw new AssertionError("Invalid element received: " + contentElement.getClass().getName());
        }

        if (!hasListener) {
            reportFailure(from, message, Reason.NO_LISTENER, decrypted, null);
        }
    }

    /**
     * Check the recipients of a signed message as required by XEP-0373 § 3.2. Otherwise the recipient of a message could forward
     * it to someone else, who would believe to be the intended recipient (Surreptitious Forwarding).
     * <p>
     * The recipient of the stanza is not sufficient, as it is not protected. Hence our own JID also has to be among the signed
     * recipients.
     * </p>
     *
     * @param message the message which contained the OpenPGP element.
     * @param ownJid our JID at the time the message was received.
     * @param contentElement the signed content element.
     * @return <code>true</code> if the message can be accepted.
     */
    private static boolean isAddressedToUs(Message message, BareJid ownJid, OpenPgpContentElement contentElement) {
        // A stanza without 'to' is addressed to our account, see RFC 6120 § 8.1.1.1.
        Jid outerTo = message.getTo();
        return contentElement.isAddressedTo(ownJid) && (outerTo == null || contentElement.isAddressedTo(outerTo));
    }

    private void reportFailure(EntityBareJid sender, Message message, Reason reason, OpenPgpMessage openPgpMessage,
                    Exception cause) {
        if (messageFailedListeners.isEmpty()) {
            // Nobody else would notice it. Everybody can send such messages, hence do not fill the log with stack traces.
            LOGGER.log(Level.FINE, "Ignoring OpenPGP message from " + sender + ": " + reason, cause);
            LOGGER.warning("Ignoring OpenPGP message from " + sender + ": " + reason);
            return;
        }
        for (OpenPgpMessageFailedListener l : messageFailedListeners) {
            notifyListener(() -> l.openPgpMessageFailed(sender, message, reason, openPgpMessage, cause));
        }
    }

    private static void notifyListener(Runnable invocation) {
        try {
            invocation.run();
        } catch (RuntimeException e) {
            LOGGER.log(Level.WARNING, "A listener for OpenPGP messages threw an exception", e);
        }
    }

    /**
     * Create a {@link PubkeyElement} which contains the OpenPGP public key of {@code owner} which belongs to
     * the {@link OpenPgpV4Fingerprint} {@code fingerprint}.
     *
     * @param store the store with the public key
     * @param owner owner of the public key
     * @param fingerprint fingerprint of the key
     * @param date date of creation of the element
     * @return {@link PubkeyElement} containing the key
     *
     * @throws MissingOpenPgpKeyException if the public key notated by the fingerprint cannot be found
     */
    private static PubkeyElement createPubkeyElement(OpenPgpStore store,
                                                     BareJid owner,
                                                     OpenPgpV4Fingerprint fingerprint,
                                                     Date date)
            throws MissingOpenPgpKeyException, IOException, PGPException {
        PGPPublicKeyRing ring = store.getPublicKeyRing(owner, fingerprint);
        if (ring != null) {
            byte[] keyBytes = ring.getEncoded(true);
            return createPubkeyElement(keyBytes, date);
        }
        throw new MissingOpenPgpKeyException(owner, fingerprint);
    }

    /**
     * Create a {@link PubkeyElement} which contains the given {@code date} base64 encoded.
     *
     * @param bytes byte representation of an OpenPGP public key
     * @param date date of creation of the element
     * @return {@link PubkeyElement} containing the key
     */
    private static PubkeyElement createPubkeyElement(byte[] bytes, Date date) {
        String base64EncodedOpenPgpPubKey = Base64.encodeToString(bytes);
        return new PubkeyElement(new PubkeyElement.PubkeyDataElement(base64EncodedOpenPgpPubKey), date);
    }

    /**
     * Add an {@link OpenPgpMessageFailedListener}. The listener gets notified about received OpenPGP messages which are not
     * accepted, for example because they can not be decrypted. Such messages are only logged if there is no listener.
     * <p>
     * A listener that references the connection prevents that the connection is garbage collected. Use
     * {@link #removeOpenPgpMessageFailedListener(OpenPgpMessageFailedListener)} once it is no longer required.
     * </p>
     *
     * @param listener the listener to add.
     * @return <code>true</code> if the listener was not already added.
     * @since 4.6
     */
    public boolean addOpenPgpMessageFailedListener(OpenPgpMessageFailedListener listener) {
        return messageFailedListeners.add(listener);
    }

    /**
     * Remove an {@link OpenPgpMessageFailedListener}.
     *
     * @param listener the listener to remove.
     * @return <code>true</code> if the listener was removed.
     * @since 4.6
     */
    public boolean removeOpenPgpMessageFailedListener(OpenPgpMessageFailedListener listener) {
        return messageFailedListeners.remove(listener);
    }

    /**
     * Register a {@link SigncryptElementReceivedListener} on the {@link OpenPgpManager}.
     * That listener will get informed whenever a {@link SigncryptElement} has been received and successfully decrypted.
     *
     * Note: This method is not intended for clients to listen for incoming {@link SigncryptElement}s.
     * Instead its purpose is to allow easy extension of XEP-0373 for custom OpenPGP profiles such as
     * OpenPGP for XMPP: Instant Messaging.
     *
     * A listener that references the connection prevents that the connection is garbage collected. Use
     * {@link #unregisterSigncryptElementReceivedListener(SigncryptElementReceivedListener)} once it is no longer required.
     *
     * @param listener listener that gets registered
     */
    public void registerSigncryptReceivedListener(SigncryptElementReceivedListener listener) {
        signcryptElementReceivedListeners.add(listener);
    }

    /**
     * Unregister a prior registered {@link SigncryptElementReceivedListener}. That listener will no longer get
     * informed about incoming decrypted {@link SigncryptElement}s.
     *
     * @param listener listener that gets unregistered
     */
    public void unregisterSigncryptElementReceivedListener(SigncryptElementReceivedListener listener) {
        signcryptElementReceivedListeners.remove(listener);
    }

    /**
     * Register a {@link SignElementReceivedListener} on the {@link OpenPgpManager}.
     * That listener will get informed whenever a {@link SignElement} has been received and successfully verified.
     *
     * Note: This method is not intended for clients to listen for incoming {@link SignElement}s.
     * Instead its purpose is to allow easy extension of XEP-0373 for custom OpenPGP profiles such as
     * OpenPGP for XMPP: Instant Messaging.
     *
     * @param listener listener that gets registered
     */
    void registerSignElementReceivedListener(SignElementReceivedListener listener) {
        signElementReceivedListeners.add(listener);
    }

    /**
     * Unregister a prior registered {@link SignElementReceivedListener}. That listener will no longer get
     * informed about incoming decrypted {@link SignElement}s.
     *
     * @param listener listener that gets unregistered
     */
    void unregisterSignElementReceivedListener(SignElementReceivedListener listener) {
        signElementReceivedListeners.remove(listener);
    }

    /**
     * Register a {@link CryptElementReceivedListener} on the {@link OpenPgpManager}.
     * That listener will get informed whenever a {@link CryptElement} has been received and successfully decrypted.
     *
     * Note: This method is not intended for clients to listen for incoming {@link CryptElement}s.
     * Instead its purpose is to allow easy extension of XEP-0373 for custom OpenPGP profiles such as
     * OpenPGP for XMPP: Instant Messaging.
     *
     * @param listener listener that gets registered
     */
    void registerCryptElementReceivedListener(CryptElementReceivedListener listener) {
        cryptElementReceivedListeners.add(listener);
    }

    /**
     * Unregister a prior registered {@link CryptElementReceivedListener}. That listener will no longer get
     * informed about incoming decrypted {@link CryptElement}s.
     *
     * @param listener listener that gets unregistered
     */
    void unregisterCryptElementReceivedListener(CryptElementReceivedListener listener) {
        cryptElementReceivedListeners.remove(listener);
    }

    /**
     * Return the {@link OpenPgpStore} of the current {@link OpenPgpProvider}. Only call this once per operation, as the
     * application may replace the provider at any time.
     *
     * @return the store, never <code>null</code>.
     * @throws IllegalStateException if no {@link OpenPgpProvider} is set, or if it has no store.
     */
    private OpenPgpStore getStoreOrThrow() {
        OpenPgpProvider provider = this.provider;
        if (provider == null) {
            throw new IllegalStateException("No OpenPgpProvider set!");
        }
        OpenPgpStore store = provider.getStore();
        if (store == null) {
            throw new IllegalStateException("The OpenPgpProvider has no OpenPgpStore");
        }
        return store;
    }

    /**
     * Throw a {@link org.jivesoftware.smack.SmackException.NotLoggedInException} if the {@link XMPPConnection} of this
     * manager is not authenticated at this point.
     *
     * @throws SmackException.NotLoggedInException if we are not authenticated
     */
    private void throwIfNotAuthenticated() throws SmackException.NotLoggedInException {
        if (!connection().isAuthenticated()) {
            throw new SmackException.NotLoggedInException();
        }
    }
}
