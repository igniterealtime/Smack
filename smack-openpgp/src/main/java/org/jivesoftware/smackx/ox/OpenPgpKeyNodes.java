/*
 *
 * Copyright 2026 Florian Schmaus.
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

import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.jivesoftware.smack.SmackException.NoResponseException;
import org.jivesoftware.smack.SmackException.NotConnectedException;
import org.jivesoftware.smack.XMPPConnection;
import org.jivesoftware.smack.XMPPException.XMPPErrorException;
import org.jivesoftware.smack.packet.ExtensionElement;
import org.jivesoftware.smack.packet.StanzaError;
import org.jivesoftware.smack.packet.XmlElement;
import org.jivesoftware.smack.provider.ProviderManager;
import org.jivesoftware.smack.util.Objects;
import org.jivesoftware.smack.util.stringencoder.Base64;

import org.jivesoftware.smackx.ox.crypto.OpenPgpProvider;
import org.jivesoftware.smackx.ox.element.PubkeyElement;
import org.jivesoftware.smackx.ox.element.PublicKeysListElement;
import org.jivesoftware.smackx.ox.exception.OpenPgpException;
import org.jivesoftware.smackx.ox.internal.PubSubNodes;
import org.jivesoftware.smackx.pubsub.AccessModel;
import org.jivesoftware.smackx.pubsub.Item;
import org.jivesoftware.smackx.pubsub.LeafNode;
import org.jivesoftware.smackx.pubsub.PayloadItem;
import org.jivesoftware.smackx.pubsub.PubSubException.NotALeafNodeException;
import org.jivesoftware.smackx.pubsub.PubSubException.NotAPubSubNodeException;
import org.jivesoftware.smackx.pubsub.PubSubManager;
import org.jivesoftware.smackx.pubsub.form.ConfigureForm;
import org.jivesoftware.smackx.pubsub.form.FillableConfigureForm;

import org.jxmpp.jid.BareJid;

/**
 * Reads and publishes the PubSub nodes with public keys of XEP-0373 § 4: one node for each key, and one with the list of all keys
 * of an account.
 * <p>
 * This is the lower level of the API: nothing happens on its own. It does not look into a key, and does not store one. All methods
 * wait for the server.
 * </p>
 * <p>
 * An account can have several clients, and each of them can have a key of its own. Therefore the entries of the list that belong to
 * other keys are published again, even if Smack does not understand them. Note that people encrypt their messages for all keys in
 * the list, hence every client that has announced its key is able to read them.
 * </p>
 * <p>
 * The entries are kept as {@link org.jivesoftware.smack.packet.StandardExtensionElement}, which can not represent all of XML. This
 * only matters for entries with content that XEP-0373 does not define: the order of text and child elements within an entry can
 * change, and text can get lost if there are also child elements. If an entry contains an element without a namespace, then only
 * its fingerprint and its date are kept, and an entry that Smack does not understand is removed.
 * </p>
 * <p>
 * The nodes have to be read before they are written. If two clients do this at the same time, then the entry of one of them, or
 * its change of a key that both have, can get lost. This class reads a node right before it writes it, so that this is unlikely.
 * The other client repairs it as soon as it announces its key again, for example after the next login.
 * </p>
 * <p>
 * The parsers for {@link PublicKeysListElement} and {@link PubkeyElement} need to be registered, which is what
 * {@link org.jivesoftware.smackx.ox.util.OpenPgpInitializer} does. Otherwise the methods throw an {@link IllegalStateException},
 * because it would look as if nothing was published.
 * </p>
 *
 * @see <a href="https://xmpp.org/extensions/xep-0373.html#announcing-discover-pubkey">
 *     XEP-0373: §4 Announcing and Discovering Public Keys via PEP</a>
 * @since 4.6
 */
public final class OpenPgpKeyNodes {

    private static final Logger LOGGER = Logger.getLogger(OpenPgpKeyNodes.class.getName());

    private static final String LIST_NODE = PubSubNodes.PUBLIC_KEYS;

    private final XMPPConnection connection;

    /**
     * Create an instance for the nodes that are reachable through a connection.
     *
     * @param connection the connection.
     */
    public OpenPgpKeyNodes(XMPPConnection connection) {
        this.connection = Objects.requireNonNull(connection);
    }

    /**
     * Fetch the list of the public keys of a user.
     *
     * @param owner the JID of the user, or <code>null</code> for our own account.
     * @return the list, or <code>null</code> if there is no node, or no list in it.
     *
     * @throws InterruptedException if the thread is interrupted.
     * @throws XMPPErrorException if the server returns an error.
     * @throws NotConnectedException if we are not connected.
     * @throws NoResponseException if the server does not respond.
     * @throws NotALeafNodeException if the node is a collection.
     * @throws IllegalStateException if the parser for the list is not registered.
     */
    public PublicKeysListElement fetchKeyList(BareJid owner) throws InterruptedException, XMPPErrorException,
                    NotConnectedException, NoResponseException, NotALeafNodeException {
        requireParser(PublicKeysListElement.ELEMENT, PublicKeysListElement.NAMESPACE);
        return fetch(owner, LIST_NODE, PublicKeysListElement.class);
    }

    /**
     * Fetch a public key of a user. Nobody has checked that this is the key with the given fingerprint.
     *
     * @param owner the JID of the user, or <code>null</code> for our own account.
     * @param fingerprint the fingerprint of the key.
     * @return the key, or <code>null</code> if there is no node, or no key in it.
     *
     * @throws InterruptedException if the thread is interrupted.
     * @throws XMPPErrorException if the server returns an error.
     * @throws NotConnectedException if we are not connected.
     * @throws NoResponseException if the server does not respond.
     * @throws NotALeafNodeException if the node is a collection.
     * @throws IllegalStateException if the parser for the key is not registered.
     */
    public PubkeyElement fetchKey(BareJid owner, OpenPgpV4Fingerprint fingerprint) throws InterruptedException, XMPPErrorException,
                    NotConnectedException, NoResponseException, NotALeafNodeException {
        String keyNodeName = getKeyNodeName(Objects.requireNonNull(fingerprint));
        requireParser(PubkeyElement.ELEMENT, PubkeyElement.NAMESPACE);
        return fetch(owner, keyNodeName, PubkeyElement.class);
    }

    /**
     * Make our key available to everybody: first the key itself, and then its entry in the list.
     * <p>
     * If there already is a published version of the key, then {@link OpenPgpProvider#mergeOwnKey(OpenPgpFingerprint, byte[], byte[])}
     * decides what is published. Nothing is published if everything is up to date, because every change causes that our contacts
     * fetch the key again. Hence this can be called after each login. It also completes a previous attempt that was aborted.
     * </p>
     * <p>
     * The nodes are created if necessary, and everybody gets access to them ({@link AccessModel#open}).
     * </p>
     *
     * @param provider the provider that merges the key with the published version.
     * @param fingerprint the fingerprint of the key.
     * @param ownKey the binary public key, without an ASCII armor. This must not contain the secret key, which is not checked.
     * @return <code>true</code> if something was published, or if the access model of a node was changed.
     *
     * @throws OpenPgpException if the provider does not merge the key, or if the node of the list contains something else than a
     *         list. The latter could be of another client, and is therefore not replaced. Nothing was published then, except if
     *         another client changed one of the nodes during the announcement.
     * @throws InterruptedException if the thread is interrupted.
     * @throws XMPPErrorException if the server returns an error.
     * @throws NotConnectedException if we are not connected.
     * @throws NoResponseException if the server does not respond.
     * @throws NotALeafNodeException if one of the node is a collection.
     * @throws IllegalArgumentException if the key is empty.
     * @throws IllegalStateException if a parser is not registered.
     */
    @SuppressWarnings("JavaUtilDate")
    public boolean announce(OpenPgpProvider provider, OpenPgpV4Fingerprint fingerprint, byte[] ownKey) throws OpenPgpException,
                    InterruptedException, XMPPErrorException, NotConnectedException, NoResponseException,
                    NotALeafNodeException {
        Objects.requireNonNull(provider);
        Objects.requireNonNull(fingerprint);
        if (ownKey.length == 0) {
            throw new IllegalArgumentException("The key is empty");
        }
        requireParser(PubkeyElement.ELEMENT, PubkeyElement.NAMESPACE);
        requireParser(PublicKeysListElement.ELEMENT, PublicKeysListElement.NAMESPACE);

        // Everything that can prevent the announcement comes first, so that it is either complete or nothing has changed.
        PubSubManager pubSubManager = PubSubManager.getInstanceFor(connection, null);
        OwnNode keyNode = new OwnNode(pubSubManager, getKeyNodeName(fingerprint));
        PubkeyElement publishedKey = keyNode.fetchKey();
        OwnNode listNode = new OwnNode(pubSubManager, LIST_NODE);
        PublicKeysListElement list = listNode.fetchList();

        byte[] publishedKeyBytes = getBytes(publishedKey);
        byte[] key = publishedKeyBytes == null ? ownKey : merge(provider, fingerprint, ownKey, publishedKeyBytes);
        boolean isKeyUpToDate = publishedKeyBytes != null && Arrays.equals(key, publishedKeyBytes);

        boolean isChanged = keyNode.createOrMakeOpen();
        boolean isKeyReplaced = false;
        if (!isKeyUpToDate) {
            // The previous requests took some time, in which another client may have changed the key, for example revoked it.
            publishedKey = keyNode.fetchKey();
            byte[] currentKeyBytes = getBytes(publishedKey);
            if (currentKeyBytes != null && !Arrays.equals(currentKeyBytes, publishedKeyBytes)) {
                key = merge(provider, fingerprint, ownKey, currentKeyBytes);
                isKeyUpToDate = Arrays.equals(key, currentKeyBytes);
                isKeyReplaced = true;
            }
        }
        if (!isKeyUpToDate) {
            PubkeyElement.PubkeyDataElement data = new PubkeyElement.PubkeyDataElement(Base64.encodeToString(key));
            keyNode.publish(new PubkeyElement(data, new Date()));
            isChanged = true;
        }

        // If another client has just replaced the key, then the list was read before that, and hence its entry may belong to the
        // previous version. This can not be determined if the key has no date.
        if (isKeyUpToDate && !isKeyReplaced && isAnnounced(list, fingerprint, publishedKey)) {
            return listNode.createOrMakeOpen() || isChanged;
        }

        if (isKeyUpToDate && publishedKey.getDate() != null && publishedKey.getDate().after(new Date())) {
            // It was published by a client whose clock is ahead. The new entry would be older than the key again, and hence be
            // replaced at each call. Fetch the key again, as another client may have changed it in the meantime.
            PubkeyElement currentKey = keyNode.fetchKey();
            if (currentKey != null) {
                keyNode.publish(new PubkeyElement(currentKey.getDataElement(), new Date()));
                isChanged = true;
            }
        }

        isChanged |= listNode.createOrMakeOpen();
        if (isChanged || isKeyReplaced) {
            // This took some time, in which another client may have changed the list.
            list = listNode.fetchList();
        }
        PublicKeysListElement.Builder builder = list != null ? list.asBuilder() : PublicKeysListElement.builder();
        builder.removeMetadata(fingerprint);
        builder.addMetadata(new PublicKeysListElement.PubkeyMetadataElement(fingerprint, new Date()));
        listNode.publish(builder.build());
        return true;
    }

    /**
     * Check if the list contains a key. The entry is older than the key if a previous attempt to publish both was aborted.
     *
     * @param list the list, or <code>null</code> if there is none.
     * @param fingerprint the fingerprint of the key.
     * @param publishedKey the published key.
     * @return <code>true</code> if our contacts know that they have to fetch this version of the key.
     */
    @SuppressWarnings("JavaUtilDate")
    private static boolean isAnnounced(PublicKeysListElement list, OpenPgpV4Fingerprint fingerprint, PubkeyElement publishedKey) {
        PublicKeysListElement.PubkeyMetadataElement entry = list != null ? list.getMetadata().get(fingerprint) : null;
        return entry != null && (publishedKey.getDate() == null || !entry.getDate().before(publishedKey.getDate()));
    }

    private static byte[] merge(OpenPgpProvider provider, OpenPgpV4Fingerprint fingerprint, byte[] ownKey, byte[] publishedKey)
                    throws OpenPgpException {
        byte[] key;
        try {
            key = provider.mergeOwnKey(fingerprint, ownKey.clone(), publishedKey.clone());
        } catch (RuntimeException e) {
            throw new OpenPgpException("The OpenPgpProvider could not merge our key", e);
        }
        if (key == null || key.length == 0) {
            throw new OpenPgpException("The OpenPgpProvider did not return our key");
        }
        return key;
    }

    /**
     * Get the published key.
     *
     * @param key the element, or <code>null</code>.
     * @return the bytes, or <code>null</code> if there is nothing that could be merged.
     */
    private static byte[] getBytes(PubkeyElement key) {
        if (key == null) {
            return null;
        }
        try {
            byte[] bytes = key.getDataElement().getPubKeyBytes();
            return bytes.length > 0 ? bytes : null;
        } catch (OpenPgpException e) {
            LOGGER.log(Level.FINE, "Our published key is malformed", e);
            return null;
        }
    }

    /**
     * Take one of our keys out of the list, and then delete its node. The node is also deleted if the list has no such entry, so
     * that an aborted attempt can be repeated.
     * <p>
     * If this was the only key, then the list is empty afterwards. The node of the list is not deleted, because our contacts would
     * not get to know this, and would continue to use the key.
     * </p>
     * <p>
     * This does not revoke the key.
     * </p>
     *
     * @param fingerprint the fingerprint of the key.
     * @return <code>true</code> if there was something to remove.
     *
     * @throws OpenPgpException if the node of the list contains something else than a list. Nothing was changed then.
     * @throws InterruptedException if the thread is interrupted.
     * @throws XMPPErrorException if the server returns an error.
     * @throws NotConnectedException if we are not connected.
     * @throws NoResponseException if the server does not respond.
     * @throws NotALeafNodeException if the list node is a collection.
     * @throws IllegalStateException if the parser for the list is not registered.
     */
    public boolean withdraw(OpenPgpV4Fingerprint fingerprint) throws OpenPgpException, InterruptedException, XMPPErrorException,
                    NotConnectedException, NoResponseException, NotALeafNodeException {
        Objects.requireNonNull(fingerprint);
        requireParser(PublicKeysListElement.ELEMENT, PublicKeysListElement.NAMESPACE);

        PubSubManager pubSubManager = PubSubManager.getInstanceFor(connection, null);
        OwnNode listNode = new OwnNode(pubSubManager, LIST_NODE);
        PublicKeysListElement.Builder remainingList = removeFrom(listNode.fetchList(), fingerprint);
        boolean isRemoved = remainingList != null;
        if (isRemoved && listNode.createOrMakeOpen()) {
            // This took some time, in which another client may have changed the list.
            remainingList = removeFrom(listNode.fetchList(), fingerprint);
        }
        if (remainingList != null) {
            listNode.publish(remainingList.build());
        }

        return pubSubManager.deleteNode(getKeyNodeName(fingerprint)) || isRemoved;
    }

    /**
     * Remove a key from a list.
     *
     * @param list the list, or <code>null</code> if there is none.
     * @param fingerprint the fingerprint of the key.
     * @return the remaining list, or <code>null</code> if the list does not contain the key.
     */
    private static PublicKeysListElement.Builder removeFrom(PublicKeysListElement list, OpenPgpV4Fingerprint fingerprint) {
        if (list == null) {
            return null;
        }
        PublicKeysListElement.Builder builder = list.asBuilder();
        return builder.removeMetadata(fingerprint) ? builder : null;
    }

    private static String getKeyNodeName(OpenPgpV4Fingerprint fingerprint) {
        return PubSubNodes.PUBLIC_KEYS + ":" + fingerprint;
    }

    private static void requireParser(String elementName, String namespace) {
        if (ProviderManager.getExtensionProvider(elementName, namespace) == null) {
            throw new IllegalStateException("There is no provider for <" + elementName + "/>. Is the OpenPgpInitializer disabled?");
        }
    }

    private <E extends ExtensionElement> E fetch(BareJid owner, String nodeName, Class<E> payloadType)
                    throws InterruptedException, XMPPErrorException, NotConnectedException, NoResponseException,
                    NotALeafNodeException {
        PubSubManager pubSubManager = PubSubManager.getInstanceFor(connection, owner);
        try {
            return PubSubNodes.getPayload(PubSubNodes.getLeafNode(pubSubManager, nodeName), payloadType);
        } catch (NotAPubSubNodeException e) {
            return null;
        } catch (XMPPErrorException e) {
            throwIfNotMissing(e);
            return null;
        }
    }

    private static void throwIfNotMissing(XMPPErrorException exception) throws XMPPErrorException {
        if (exception.getStanzaError().getCondition() != StanzaError.Condition.item_not_found) {
            throw exception;
        }
    }

    /**
     * A node of our account, which may not exist yet.
     */
    private static final class OwnNode {

        private final PubSubManager pubSubManager;
        private final String name;

        /**
         * The node, or <code>null</code> if it does not exist.
         */
        private LeafNode node;

        /**
         * The configuration of the node, or <code>null</code> if it is known that nothing has to be changed.
         */
        private ConfigureForm configuration;

        private boolean isLookedUp;

        private OwnNode(PubSubManager pubSubManager, String name) {
            this.pubSubManager = pubSubManager;
            this.name = name;
        }

        private void lookUp() throws InterruptedException, XMPPErrorException, NotConnectedException,
                        NoResponseException, NotALeafNodeException {
            node = find();
            if (node != null) {
                try {
                    configuration = node.getNodeConfiguration();
                } catch (XMPPErrorException e) {
                    throwIfNotMissing(e);
                    // The PubSubManager still knew a node that was deleted by another client. Now it looks the node up again.
                    node = find();
                    configuration = node != null ? node.getNodeConfiguration() : null;
                }
            }
            isLookedUp = true;
        }

        private LeafNode find() throws InterruptedException, XMPPErrorException, NotConnectedException,
                        NoResponseException, NotALeafNodeException {
            try {
                return pubSubManager.getLeafNode(name);
            } catch (NotAPubSubNodeException e) {
                return null;
            } catch (XMPPErrorException e) {
                throwIfNotMissing(e);
                return null;
            }
        }

        /**
         * Fetch the latest payload of the node.
         *
         * @return the payload, or <code>null</code> if there is no node, or nothing in it.
         */
        private XmlElement fetchPayload() throws InterruptedException, XMPPErrorException, NotConnectedException,
                        NoResponseException, NotALeafNodeException {
            if (!isLookedUp) {
                lookUp();
            }
            if (node == null) {
                return null;
            }
            List<Item> items;
            try {
                items = node.getItems(1);
            } catch (XMPPErrorException e) {
                throwIfNotMissing(e);
                node = null;
                return null;
            }
            Item item = items.isEmpty() ? null : items.get(0);
            return item instanceof PayloadItem ? ((PayloadItem<?>) item).getPayload() : null;
        }

        private PubkeyElement fetchKey() throws InterruptedException, XMPPErrorException, NotConnectedException,
                        NoResponseException, NotALeafNodeException {
            XmlElement payload = fetchPayload();
            // This node is only for our key, hence everything else can be replaced.
            return payload instanceof PubkeyElement ? (PubkeyElement) payload : null;
        }

        private PublicKeysListElement fetchList() throws OpenPgpException, InterruptedException, XMPPErrorException,
                        NotConnectedException, NoResponseException, NotALeafNodeException {
            XmlElement payload = fetchPayload();
            if (payload != null && !(payload instanceof PublicKeysListElement)) {
                throw new OpenPgpException("The node " + name + " contains a <" + payload.getElementName()
                                + "/> element instead of a list of keys");
            }
            return (PublicKeysListElement) payload;
        }

        /**
         * Ensure that the node exists, and that everybody has access to it.
         *
         * @return <code>true</code> if something was changed.
         */
        private boolean createOrMakeOpen() throws InterruptedException, XMPPErrorException, NotConnectedException,
                        NoResponseException, NotALeafNodeException {
            if (node == null) {
                node = pubSubManager.getOrCreateLeafNode(name);
                PubSubNodes.changeAccessModelIfNecessary(node, AccessModel.open);
                configuration = null;
                return true;
            }
            if (configuration == null || configuration.getAccessModel() == AccessModel.open) {
                return false;
            }
            FillableConfigureForm newConfiguration = configuration.getFillableForm();
            newConfiguration.setAccessModel(AccessModel.open);
            node.sendConfigurationForm(newConfiguration);
            configuration = null;
            return true;
        }

        private void publish(ExtensionElement payload) throws InterruptedException, XMPPErrorException, NotConnectedException,
                        NoResponseException, NotALeafNodeException {
            if (node == null) {
                // Another client has deleted it in the meantime.
                createOrMakeOpen();
            }
            node.publish(new PayloadItem<>(payload));
        }
    }
}
