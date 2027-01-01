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
package org.jivesoftware.smackx.ox;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.InvalidAlgorithmParameterException;
import java.security.NoSuchAlgorithmException;
import java.security.NoSuchProviderException;
import java.text.ParseException;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;

import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.packet.StanzaError;
import org.jivesoftware.smack.test.util.LogRecordCounter;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.stringencoder.Base64;

import org.jivesoftware.smackx.ox.crypto.PainlessOpenPgpProvider;
import org.jivesoftware.smackx.ox.element.PubkeyElement;
import org.jivesoftware.smackx.ox.exception.MissingUserIdOnKeyException;
import org.jivesoftware.smackx.ox.exception.OpenPgpException;
import org.jivesoftware.smackx.ox.internal.OpenPgpKeyUtil;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;
import org.jivesoftware.smackx.ox.store.filebased.FileBasedOpenPgpStore;
import org.jivesoftware.smackx.ox.util.OpenPgpPubSubUtil;

import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPPublicKey;
import org.bouncycastle.openpgp.PGPPublicKeyRing;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.bouncycastle.openpgp.PGPSecretKeyRingCollection;
import org.bouncycastle.openpgp.PGPSignature;
import org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jxmpp.jid.BareJid;
import org.jxmpp.util.XmppDateTime;
import org.pgpainless.PGPainless;
import org.pgpainless.key.info.KeyRingInfo;
import org.pgpainless.key.protection.SecretKeyRingProtector;

/**
 * Tests handling and publishing the own keys.
 */
@SuppressWarnings("JavaUtilDate")
public class OwnKeyTest extends SmackTestSuite {

    private static final SecretKeyRingProtector UNPROTECTED = SecretKeyRingProtector.unprotectedKeys();

    private static final String PUBLIC_KEYS = PepTestConnection.PUBLIC_KEYS;

    private static final String OLD_DATE = "2020-01-01T00:00:00.000Z";

    @TempDir
    private Path directory;

    private PepTestConnection connection;
    private OpenPgpManager manager;
    private OpenPgpStore store;
    private BareJid ownJid;
    private PGPSecretKeyRing key;
    private OpenPgpV4Fingerprint fingerprint;

    @BeforeEach
    public void setUp() throws SmackException, IOException, XMPPException, InterruptedException, PGPException,
                    NoSuchAlgorithmException, NoSuchProviderException, InvalidAlgorithmParameterException {
        connection = new PepTestConnection();
        store = new FileBasedOpenPgpStore(directory.toFile());
        manager = OpenPgpManager.getInstanceFor(connection);
        manager.setOpenPgpProvider(new PainlessOpenPgpProvider(store));
        ownJid = manager.getJidOrThrow();
        key = store.generateKeyRing(ownJid);
        fingerprint = OpenPgpKeyUtil.getFingerprint(key);
    }

    @Test
    public void onlySecretKeyIsImportedTest() throws SmackException, XMPPException, InterruptedException, IOException,
                    PGPException, NoSuchAlgorithmException, NoSuchProviderException, InvalidAlgorithmParameterException,
                    MissingUserIdOnKeyException {
        store.importSecretKey(ownJid, key);
        OpenPgpSelf self = manager.getOpenPgpSelf();
        assertArrayEquals(key.toCertificate().getEncoded(), self.getAnnouncedPublicKeys().getEncoded());
        assertNull(self.getTrustedAnnouncedKeys());
        self.trust(fingerprint);
        assertEquals(1, self.getTrustedAnnouncedKeys().size());

        manager.announceSupportAndPublish();
        assertTrue(connection.nodes.containsKey(getKeyNode(fingerprint)));
        assertArrayEquals(key.toCertificate().getEncoded(), store.getPublicKeysOf(ownJid).getEncoded());
    }

    @Test
    public void noKeyTest() throws SmackException, IOException, PGPException {
        OpenPgpSelf self = manager.getOpenPgpSelf();
        assertFalse(self.hasSecretKeyAvailable());
        assertNull(self.getAnnouncedPublicKeys());
        assertNull(self.getTrustedAnnouncedKeys());
    }

    /**
     * The application may replace the provider at any time. A new key must not end up in another store than the one it is
     * published from.
     *
     * @throws SmackException if the test fails.
     * @throws XMPPException if the test fails.
     * @throws InterruptedException if the test fails.
     * @throws IOException if the test fails.
     * @throws PGPException if the test fails.
     * @throws NoSuchAlgorithmException if the test fails.
     * @throws NoSuchProviderException if the test fails.
     * @throws InvalidAlgorithmParameterException if the test fails.
     */
    @Test
    public void storeIsOnlyReadOncePerOperationTest() throws SmackException, XMPPException, InterruptedException,
                    IOException, PGPException, NoSuchAlgorithmException, NoSuchProviderException,
                    InvalidAlgorithmParameterException {
        AtomicInteger invocations = new AtomicInteger();
        manager.setOpenPgpProvider(new PainlessOpenPgpProvider(store) {
            @Override
            public OpenPgpStore getStore() {
                invocations.incrementAndGet();
                return super.getStore();
            }
        });

        manager.announceSupportAndPublish();
        assertEquals(1, invocations.get());

        manager.generateAndImportKeyPair(ownJid);
        assertEquals(2, invocations.get());
    }

    @Test
    public void methodsRequireStoreTest() {
        manager.setOpenPgpProvider(new PainlessOpenPgpProvider(store) {
            @Override
            public OpenPgpStore getStore() {
                return null;
            }
        });
        assertMethodsThrowIllegalStateException();

        manager.setOpenPgpProvider(null);
        assertMethodsThrowIllegalStateException();

        assertEquals(Collections.emptyList(), connection.takeRequests());
    }

    private void assertMethodsThrowIllegalStateException() {
        assertThrows(IllegalStateException.class, () -> manager.getOpenPgpSelf());
        assertThrows(IllegalStateException.class, () -> manager.getOpenPgpContact(ownJid.asEntityBareJidOrThrow()));
        assertThrows(IllegalStateException.class, () -> manager.getOurFingerprint());
        assertThrows(IllegalStateException.class, () -> manager.hasSecretKeysAvailable());
        assertThrows(IllegalStateException.class, () -> manager.generateKeyRing(ownJid));
        assertThrows(IllegalStateException.class, () -> manager.generateAndImportKeyPair(ownJid));
        assertThrows(IllegalStateException.class, () -> manager.announceSupportAndPublish());
        assertThrows(IllegalStateException.class, () -> manager.backupSecretKeyToServer(availableKeys -> availableKeys));
        assertThrows(IllegalStateException.class, () -> manager.restoreSecretKeyServerBackup(() -> {
            throw new AssertionError("Must not ask for the backup code");
        }));
    }

    @Test
    public void emptyCollectionOfSecretKeysTest() throws SmackException, IOException, PGPException {
        manager.setOpenPgpProvider(new PainlessOpenPgpProvider(new FileBasedOpenPgpStore(directory.toFile()) {
            @Override
            public PGPSecretKeyRingCollection getSecretKeysOf(BareJid owner) throws IOException, PGPException {
                return new PGPSecretKeyRingCollection(Collections.<PGPSecretKeyRing>emptyList());
            }
        }));
        assertFalse(manager.hasSecretKeysAvailable());
        assertNull(manager.getOurFingerprint());
    }

    @Test
    public void unusableKeyIsLoggedTest() throws SmackException, XMPPException, InterruptedException, IOException,
                    PGPException, NoSuchAlgorithmException, NoSuchProviderException, InvalidAlgorithmParameterException,
                    MissingUserIdOnKeyException {
        store.importSecretKey(ownJid, key);
        try (LogRecordCounter counter = LogRecordCounter.attachTo(OpenPgpManager.class, Level.WARNING)) {
            manager.announceSupportAndPublish();
            assertEquals(0, counter.getCount());

            store.importSecretKey(ownJid, PGPainless.modifyKeyRing(key).revoke(UNPROTECTED).done().getPGPSecretKeyRing());
            assertTrue(manager.hasSecretKeysAvailable());
            manager.announceSupportAndPublish();
            assertEquals(1, counter.getCount());
        }
    }

    @Test
    public void unchangedKeyIsNotPublishedAgainTest() throws SmackException, XMPPException, InterruptedException,
                    IOException, PGPException, NoSuchAlgorithmException, NoSuchProviderException,
                    InvalidAlgorithmParameterException {
        manager.announceSupportAndPublish();
        assertEquals(Arrays.asList("publish " + getKeyNode(manager.getOurFingerprint()), "publish " + PUBLIC_KEYS),
                        takePublishRequests());
        assertEquals("open", connection.getAccessModel(PUBLIC_KEYS));

        manager.announceSupportAndPublish();
        assertEquals(Collections.emptyList(), takePublishRequests());
    }

    @Test
    public void nodesDeletedByOtherClientAreCreatedAgainTest() throws SmackException, XMPPException, InterruptedException,
                    IOException, PGPException, NoSuchAlgorithmException, NoSuchProviderException,
                    InvalidAlgorithmParameterException {
        manager.announceSupportAndPublish();
        String keyNode = getKeyNode(manager.getOurFingerprint());

        for (List<String> deletedNodes : Arrays.asList(Collections.singletonList(keyNode),
                        Collections.singletonList(PUBLIC_KEYS), Arrays.asList(keyNode, PUBLIC_KEYS))) {
            connection.nodes.keySet().removeAll(deletedNodes);
            manager.announceSupportAndPublish();
            assertEquals(new HashSet<>(Arrays.asList(keyNode, PUBLIC_KEYS)), connection.nodes.keySet());
            assertEquals("open", connection.getAccessModel(keyNode));
            assertEquals("open", connection.getAccessModel(PUBLIC_KEYS));
            assertEquals(Collections.singleton(manager.getOurFingerprint()),
                            OpenPgpPubSubUtil.fetchPubkeysList(connection).getMetadata().keySet());

            connection.takeRequests();
            manager.announceSupportAndPublish();
            assertEquals(Arrays.asList("items " + keyNode, "configuration " + keyNode, "items " + keyNode,
                            "configuration " + PUBLIC_KEYS, "items " + PUBLIC_KEYS), connection.takeRequests());
        }
    }

    @Test
    public void changedKeyIsPublishedTest() throws SmackException, XMPPException, InterruptedException, IOException,
                    PGPException, NoSuchAlgorithmException, NoSuchProviderException, InvalidAlgorithmParameterException,
                    MissingUserIdOnKeyException, ParseException {
        store.importSecretKey(ownJid, key);
        manager.announceSupportAndPublish();
        setPublishedDates(OLD_DATE);
        takePublishRequests();

        PGPSecretKeyRing keyWithOtherUserId = PGPainless.modifyKeyRing(key).addUserId("Alice", UNPROTECTED).done().getPGPSecretKeyRing();
        PGPSecretKeyRing revokedKey = PGPainless.modifyKeyRing(key).revoke(UNPROTECTED).done().getPGPSecretKeyRing();
        for (int i = 0; i < 2; i++) {
            if (i == 0) {
                store.importPublicKey(ownJid, keyWithOtherUserId.toCertificate());
            } else {
                store.importSecretKey(ownJid, revokedKey);
            }
            manager.announceSupportAndPublish();
            assertEquals(Arrays.asList("publish " + getKeyNode(fingerprint), "publish " + PUBLIC_KEYS), takePublishRequests());
            assertTrue(getAnnouncedDate(fingerprint).after(XmppDateTime.parseDate(OLD_DATE)));
        }

        KeyRingInfo info = new KeyRingInfo(getPublishedKey());
        assertTrue(info.getUserIds().contains("Alice"));
        assertRevoked(info);
    }

    /**
     * Another client of the user published a newer version of the key.
     *
     * @throws SmackException if the test fails.
     * @throws XMPPException if the test fails.
     * @throws InterruptedException if the test fails.
     * @throws IOException if the test fails.
     * @throws PGPException if the test fails.
     * @throws NoSuchAlgorithmException if the test fails.
     * @throws NoSuchProviderException if the test fails.
     * @throws InvalidAlgorithmParameterException if the test fails.
     * @throws MissingUserIdOnKeyException if the test fails.
     */
    @Test
    public void newerPublishedKeyIsMergedTest() throws SmackException, XMPPException, InterruptedException, IOException,
                    PGPException, NoSuchAlgorithmException, NoSuchProviderException, InvalidAlgorithmParameterException,
                    MissingUserIdOnKeyException {
        store.importSecretKey(ownJid, key);
        manager.announceSupportAndPublish();
        PGPPublicKeyRing publishedKey = PGPainless.modifyKeyRing(key).addUserId("Alice", UNPROTECTED).done().getPGPSecretKeyRing().toCertificate();
        setPublishedKey(publishedKey.getEncoded());
        takePublishRequests();

        manager.announceSupportAndPublish();
        assertEquals(Collections.emptyList(), takePublishRequests());
        assertArrayEquals(publishedKey.getEncoded(), store.getPublicKeysOf(ownJid).getEncoded());

        // Now both were changed.
        PGPSecretKeyRing revokedKey = PGPainless.modifyKeyRing(key).revoke(UNPROTECTED).done().getPGPSecretKeyRing();
        store.importSecretKey(ownJid, revokedKey);
        store.importPublicKey(ownJid, revokedKey.toCertificate());
        setPublishedKey(PGPainless.modifyKeyRing(key).addUserId("Bob", UNPROTECTED).done().getPGPSecretKeyRing().toCertificate().getEncoded());
        manager.announceSupportAndPublish();
        assertEquals(Arrays.asList("publish " + getKeyNode(fingerprint), "publish " + PUBLIC_KEYS), takePublishRequests());
        KeyRingInfo info = new KeyRingInfo(getPublishedKey());
        assertTrue(info.getUserIds().containsAll(Arrays.asList("Alice", "Bob")));
        assertRevoked(info);
    }

    @Test
    public void otherKeyIsPublishedIfPublishedKeyIsRevokedTest() throws SmackException, XMPPException,
                    InterruptedException, IOException, PGPException, NoSuchAlgorithmException, NoSuchProviderException,
                    InvalidAlgorithmParameterException, MissingUserIdOnKeyException {
        PGPSecretKeyRing otherKey = store.generateKeyRing(ownJid);
        store.importSecretKey(ownJid, key);
        store.importSecretKey(ownJid, otherKey);
        manager.announceSupportAndPublish();

        OpenPgpV4Fingerprint firstFingerprint = manager.getOurFingerprint();
        PGPSecretKeyRing firstKey = firstFingerprint.equals(fingerprint) ? key : otherKey;
        OpenPgpV4Fingerprint secondFingerprint = OpenPgpKeyUtil.getFingerprint(firstKey.equals(key) ? otherKey : key);
        connection.nodes.put(getKeyNode(firstFingerprint), toItem(
                        PGPainless.modifyKeyRing(firstKey).revoke(UNPROTECTED).done().getPGPSecretKeyRing().toCertificate().getEncoded()));
        takePublishRequests();

        manager.announceSupportAndPublish();
        assertEquals(secondFingerprint, manager.getOurFingerprint());
        assertEquals(Arrays.asList("publish " + getKeyNode(secondFingerprint), "publish " + PUBLIC_KEYS), takePublishRequests());
        assertEquals(new HashSet<>(Arrays.asList(firstFingerprint, secondFingerprint)),
                        OpenPgpPubSubUtil.fetchPubkeysList(connection).getMetadata().keySet());
    }

    @Test
    public void unusablePublishedKeyIsReplacedTest() throws SmackException, XMPPException, InterruptedException,
                    IOException, PGPException, NoSuchAlgorithmException, NoSuchProviderException,
                    InvalidAlgorithmParameterException, MissingUserIdOnKeyException {
        store.importSecretKey(ownJid, key);
        manager.announceSupportAndPublish();

        byte[] otherKey = store.generateKeyRing(ownJid).toCertificate().getEncoded();
        PGPPublicKeyRing incompleteKey = key.toCertificate();
        Iterator<PGPPublicKey> subkeys = key.getPublicKeys();
        subkeys.next();
        incompleteKey = PGPPublicKeyRing.removePublicKey(incompleteKey, subkeys.next());
        String[] items = {
            toItem(new byte[] { 1, 2, 3 }),
            toItem(otherKey),
            toItem(incompleteKey.getEncoded()),
            "<item id='1'><pubkey xmlns='urn:xmpp:openpgp:0'/></item>",
            "<item id='1'/>",
            "",
        };
        for (String item : items) {
            connection.nodes.put(getKeyNode(fingerprint), item);
            takePublishRequests();
            manager.announceSupportAndPublish();
            assertEquals(Arrays.asList("publish " + getKeyNode(fingerprint), "publish " + PUBLIC_KEYS), takePublishRequests());
            assertArrayEquals(key.toCertificate().getEncoded(), getPublishedKey().getEncoded());
        }
        assertEquals(1, store.getPublicKeysOf(ownJid).size());
    }

    @Test
    public void missingEntryOfListIsAddedTest() throws SmackException, XMPPException, InterruptedException, IOException,
                    PGPException, NoSuchAlgorithmException, NoSuchProviderException, InvalidAlgorithmParameterException,
                    MissingUserIdOnKeyException, ParseException {
        store.importSecretKey(ownJid, key);
        manager.announceSupportAndPublish();

        OpenPgpV4Fingerprint otherFingerprint = OpenPgpV4Fingerprint.from("DEADBEEFDEADBEEFDEADBEEFDEADBEEFDEADBEEF");
        connection.nodes.put(PUBLIC_KEYS, "<item id='1'><public-keys-list xmlns='urn:xmpp:openpgp:0'><pubkey-metadata "
                        + "v4-fingerprint='" + otherFingerprint + "' date='" + OLD_DATE + "'/></public-keys-list></item>");
        takePublishRequests();
        manager.announceSupportAndPublish();
        assertEquals(Collections.singletonList("publish " + PUBLIC_KEYS), takePublishRequests());
        assertEquals(new HashSet<>(Arrays.asList(fingerprint, otherFingerprint)),
                        OpenPgpPubSubUtil.fetchPubkeysList(connection).getMetadata().keySet());
        assertEquals(XmppDateTime.parseDate(OLD_DATE), getAnnouncedDate(otherFingerprint));
    }

    /**
     * For example, because the connection was lost after the key was published.
     *
     * @throws SmackException if the test fails.
     * @throws XMPPException if the test fails.
     * @throws InterruptedException if the test fails.
     * @throws IOException if the test fails.
     * @throws PGPException if the test fails.
     * @throws NoSuchAlgorithmException if the test fails.
     * @throws NoSuchProviderException if the test fails.
     * @throws InvalidAlgorithmParameterException if the test fails.
     * @throws MissingUserIdOnKeyException if the test fails.
     */
    @Test
    public void outdatedEntryOfListIsUpdatedTest() throws SmackException, XMPPException, InterruptedException,
                    IOException, PGPException, NoSuchAlgorithmException, NoSuchProviderException,
                    InvalidAlgorithmParameterException, MissingUserIdOnKeyException {
        store.importSecretKey(ownJid, key);
        manager.announceSupportAndPublish();
        connection.nodes.computeIfPresent(PUBLIC_KEYS, (node, item) -> withDate(item, OLD_DATE));
        takePublishRequests();

        manager.announceSupportAndPublish();
        assertEquals(Collections.singletonList("publish " + PUBLIC_KEYS), takePublishRequests());
        manager.announceSupportAndPublish();
        assertEquals(Collections.emptyList(), takePublishRequests());
    }

    /**
     * Two clients changed the key before they knew the change of the other one. Afterwards the order of the signatures
     * differs between their stores.
     *
     * @throws SmackException if the test fails.
     * @throws XMPPException if the test fails.
     * @throws InterruptedException if the test fails.
     * @throws IOException if the test fails.
     * @throws PGPException if the test fails.
     * @throws NoSuchAlgorithmException if the test fails.
     * @throws NoSuchProviderException if the test fails.
     * @throws InvalidAlgorithmParameterException if the test fails.
     * @throws MissingUserIdOnKeyException if the test fails.
     */
    @Test
    public void clientsWithDifferentOrderSettleTest() throws SmackException, XMPPException, InterruptedException,
                    IOException, PGPException, NoSuchAlgorithmException, NoSuchProviderException,
                    InvalidAlgorithmParameterException, MissingUserIdOnKeyException {
        Date expiration = new Date(System.currentTimeMillis() + 24 * 60 * 60 * 1000L);
        Date otherExpiration = new Date(expiration.getTime() + 24 * 60 * 60 * 1000L);
        PGPSecretKeyRing[][] changedKeys = {
            { PGPainless.modifyKeyRing(key).addUserId("Alice", UNPROTECTED).done().getPGPSecretKeyRing(),
                PGPainless.modifyKeyRing(key).addUserId("Bob", UNPROTECTED).done().getPGPSecretKeyRing() },
            { PGPainless.modifyKeyRing(key).setExpirationDate(expiration, UNPROTECTED).done().getPGPSecretKeyRing(),
                PGPainless.modifyKeyRing(key).setExpirationDate(otherExpiration, UNPROTECTED).done().getPGPSecretKeyRing() },
            { PGPainless.modifyKeyRing(key).setExpirationDate(expiration, UNPROTECTED).done().getPGPSecretKeyRing(),
                PGPainless.modifyKeyRing(key).revoke(UNPROTECTED).done().getPGPSecretKeyRing() },
        };

        PepTestConnection otherConnection = new PepTestConnection();
        OpenPgpManager otherManager = OpenPgpManager.getInstanceFor(otherConnection);
        for (int i = 0; i < changedKeys.length; i++) {
            store = new FileBasedOpenPgpStore(directory.resolve("client" + i).toFile());
            OpenPgpStore otherStore = new FileBasedOpenPgpStore(directory.resolve("other-client" + i).toFile());
            manager.setOpenPgpProvider(new PainlessOpenPgpProvider(store));
            otherManager.setOpenPgpProvider(new PainlessOpenPgpProvider(otherStore));
            connection.nodes.replaceAll((node, item) -> "");
            store.importSecretKey(ownJid, key);
            otherStore.importSecretKey(ownJid, key);
            announceAndCopyNodes(manager, connection, otherConnection);
            announceAndCopyNodes(otherManager, otherConnection, connection);

            store.importSecretKey(ownJid, changedKeys[i][0]);
            otherStore.importSecretKey(ownJid, changedKeys[i][1]);
            List<String> publishRequests = Arrays.asList("publish " + getKeyNode(fingerprint), "publish " + PUBLIC_KEYS);
            assertEquals(publishRequests, announceAndCopyNodes(manager, connection, otherConnection));
            assertEquals(publishRequests, announceAndCopyNodes(otherManager, otherConnection, connection));

            for (int j = 0; j < 2; j++) {
                assertEquals(Collections.emptyList(), announceAndCopyNodes(manager, connection, otherConnection));
                assertEquals(Collections.emptyList(), announceAndCopyNodes(otherManager, otherConnection, connection));
            }

            // Both changes are published.
            Set<ByteBuffer> publishedSignatures = getSignatures(getPublishedKey());
            for (PGPSecretKeyRing changedKey : changedKeys[i]) {
                assertTrue(publishedSignatures.containsAll(getSignatures(changedKey.toCertificate())));
            }
            assertEquals(publishedSignatures, getSignatures(store.getPublicKeyRing(ownJid, fingerprint)));
            assertEquals(publishedSignatures, getSignatures(otherStore.getPublicKeyRing(ownJid, fingerprint)));
        }
        assertRevoked(new KeyRingInfo(getPublishedKey()));
    }

    /**
     * Another client publishes a revocation after this one fetched the published key in order to merge it.
     *
     * @throws SmackException if the test fails.
     * @throws XMPPException if the test fails.
     * @throws InterruptedException if the test fails.
     * @throws IOException if the test fails.
     * @throws PGPException if the test fails.
     * @throws NoSuchAlgorithmException if the test fails.
     * @throws NoSuchProviderException if the test fails.
     * @throws InvalidAlgorithmParameterException if the test fails.
     * @throws MissingUserIdOnKeyException if the test fails.
     */
    @Test
    public void concurrentlyPublishedRevocationIsKeptTest() throws SmackException, XMPPException, InterruptedException,
                    IOException, PGPException, NoSuchAlgorithmException, NoSuchProviderException,
                    InvalidAlgorithmParameterException, MissingUserIdOnKeyException {
        store.importSecretKey(ownJid, key);
        manager.announceSupportAndPublish();
        String revokedKey = toItem(PGPainless.modifyKeyRing(key).revoke(UNPROTECTED).done().getPGPSecretKeyRing().toCertificate().getEncoded());
        String keyNode = getKeyNode(fingerprint);
        PGPSecretKeyRing changedKey = PGPainless.modifyKeyRing(key).addUserId("Alice", UNPROTECTED).done().getPGPSecretKeyRing();

        for (boolean isKeyChanged : new boolean[] { false, true }) {
            store = new FileBasedOpenPgpStore(directory.resolve("client-" + isKeyChanged).toFile());
            manager.setOpenPgpProvider(new PainlessOpenPgpProvider(store));
            store.importSecretKey(ownJid, isKeyChanged ? changedKey : key);
            setPublishedKey(key.toCertificate().getEncoded());
            takePublishRequests();

            publishBeforeItemsRequest(2, keyNode, revokedKey);
            manager.announceSupportAndPublish();
            assertEquals(isKeyChanged ? Arrays.asList("publish " + keyNode, "publish " + PUBLIC_KEYS)
                            : Collections.emptyList(), takePublishRequests());
            KeyRingInfo info = new KeyRingInfo(getPublishedKey());
            assertRevoked(info);
            assertEquals(isKeyChanged, info.getUserIds().contains("Alice"));

            // Now this client gets to know the revocation.
            assertTrue(manager.getOpenPgpSelf().hasUsableSigningKey());
            manager.announceSupportAndPublish();
            assertEquals(Collections.emptyList(), takePublishRequests());
            assertFalse(manager.getOpenPgpSelf().hasUsableSigningKey());
        }
    }

    @Test
    public void failedRequestOfPublishedKeyIsReportedTest() throws SmackException, XMPPException, InterruptedException,
                    IOException, PGPException, NoSuchAlgorithmException, NoSuchProviderException,
                    InvalidAlgorithmParameterException, MissingUserIdOnKeyException {
        store.importSecretKey(ownJid, key);
        manager.announceSupportAndPublish();
        String keyNode = getKeyNode(fingerprint);
        setPublishedKey(PGPainless.modifyKeyRing(key).revoke(UNPROTECTED).done().getPGPSecretKeyRing().toCertificate().getEncoded());
        store.importSecretKey(ownJid, PGPainless.modifyKeyRing(key).addUserId("Alice", UNPROTECTED).done().getPGPSecretKeyRing());
        takePublishRequests();

        // Only the first request fails.
        connection.errors.put(keyNode, "resource-constraint");
        int[] requests = { 0 };
        connection.beforeItems = () -> {
            requests[0]++;
            if (requests[0] == 2) {
                connection.errors.clear();
            }
        };
        XMPPException.XMPPErrorException exception = assertThrows(XMPPException.XMPPErrorException.class,
                        () -> manager.announceSupportAndPublish());
        assertEquals(StanzaError.Condition.resource_constraint, exception.getStanzaError().getCondition());
        assertEquals(Collections.emptyList(), takePublishRequests());

        connection.beforeItems = null;
        connection.errors.clear();
        manager.announceSupportAndPublish();
        assertEquals(Arrays.asList("publish " + keyNode, "publish " + PUBLIC_KEYS), takePublishRequests());
        KeyRingInfo info = new KeyRingInfo(getPublishedKey());
        assertTrue(info.getUserIds().contains("Alice"));
        assertRevoked(info);
        assertFalse(manager.getOpenPgpSelf().hasUsableSigningKey());
    }

    @Test
    public void publishedCertificationOfOtherKeyIsKeptTest() throws SmackException, XMPPException, InterruptedException,
                    IOException, PGPException, NoSuchAlgorithmException, NoSuchProviderException,
                    InvalidAlgorithmParameterException, MissingUserIdOnKeyException {
        store.importSecretKey(ownJid, key);
        manager.announceSupportAndPublish();
        PGPainless api = PGPainless.getInstance();
        PGPPublicKeyRing certifiedKey = api.generateCertification()
                        .certifyUserId("xmpp:" + ownJid, api.toCertificate(key.toCertificate()))
                        .withKey(api.generateKey().modernKeyRing("Carol"), UNPROTECTED).build()
                        .getCertifiedCertificate().getPGPPublicKeyRing();
        setPublishedKey(certifiedKey.getEncoded());
        takePublishRequests();

        manager.announceSupportAndPublish();
        assertEquals(Collections.emptyList(), takePublishRequests());
        assertArrayEquals(certifiedKey.getEncoded(), getPublishedKey().getEncoded());

        // Smack does not store the certification, but this must not prevent that a change is published.
        store.importSecretKey(ownJid, PGPainless.modifyKeyRing(key).revoke(UNPROTECTED).done().getPGPSecretKeyRing());
        manager.announceSupportAndPublish();
        assertEquals(Arrays.asList("publish " + getKeyNode(fingerprint), "publish " + PUBLIC_KEYS), takePublishRequests());
        assertRevoked(new KeyRingInfo(getPublishedKey()));
        manager.announceSupportAndPublish();
        assertEquals(Collections.emptyList(), takePublishRequests());
    }

    /**
     * The key was published by a client whose clock is ahead.
     *
     * @throws SmackException if the test fails.
     * @throws XMPPException if the test fails.
     * @throws InterruptedException if the test fails.
     * @throws IOException if the test fails.
     * @throws PGPException if the test fails.
     * @throws NoSuchAlgorithmException if the test fails.
     * @throws NoSuchProviderException if the test fails.
     * @throws InvalidAlgorithmParameterException if the test fails.
     * @throws MissingUserIdOnKeyException if the test fails.
     */
    @Test
    public void publishedDateInFutureIsReplacedOnceTest() throws SmackException, XMPPException, InterruptedException,
                    IOException, PGPException, NoSuchAlgorithmException, NoSuchProviderException,
                    InvalidAlgorithmParameterException, MissingUserIdOnKeyException {
        store.importSecretKey(ownJid, key);
        manager.announceSupportAndPublish();
        String keyNode = getKeyNode(fingerprint);
        String futureDate = XmppDateTime.formatXEP0082Date(new Date(System.currentTimeMillis() + 24 * 60 * 60 * 1000L));
        connection.nodes.computeIfPresent(keyNode, (node, item) -> withDate(item, futureDate));
        takePublishRequests();

        // Another client publishes a revocation in the meantime.
        String revokedKey = toItem(PGPainless.modifyKeyRing(key).revoke(UNPROTECTED).done().getPGPSecretKeyRing().toCertificate().getEncoded());
        publishBeforeItemsRequest(4, keyNode, revokedKey);
        manager.announceSupportAndPublish();
        connection.beforeItems = null;
        assertEquals(Arrays.asList("publish " + keyNode, "publish " + PUBLIC_KEYS), takePublishRequests());
        assertRevoked(new KeyRingInfo(getPublishedKey()));
        assertFalse(OpenPgpPubSubUtil.fetchPubkey(connection, null, fingerprint).getDate().after(new Date()));

        manager.announceSupportAndPublish();
        assertEquals(Collections.emptyList(), takePublishRequests());

        // Keep the dates if the entry of the list matches. The clock of this client may as well be the one that is wrong, and
        // then the contacts would consider the entry to be outdated.
        setPublishedDates(futureDate);
        manager.announceSupportAndPublish();
        assertEquals(Collections.emptyList(), takePublishRequests());
    }

    @Test
    public void mergeOwnKeyTest() throws OpenPgpException, IOException, PGPException, NoSuchAlgorithmException,
                    NoSuchProviderException, InvalidAlgorithmParameterException {
        PainlessOpenPgpProvider provider = new PainlessOpenPgpProvider(store);
        byte[] ownKey = key.toCertificate().getEncoded();
        byte[] changedKey = PGPainless.modifyKeyRing(key).addUserId("Alice", UNPROTECTED).done().getPGPSecretKeyRing()
                        .toCertificate().getEncoded();
        byte[] revokedKey = PGPainless.modifyKeyRing(key).revoke(UNPROTECTED).done().getPGPSecretKeyRing()
                        .toCertificate().getEncoded();
        byte[] otherKey = store.generateKeyRing(ownJid).toCertificate().getEncoded();

        byte[] publishedKey = ownKey.clone();
        assertSame(publishedKey, provider.mergeOwnKey(fingerprint, ownKey, publishedKey));
        // There is nothing to add to the published version.
        assertSame(revokedKey, provider.mergeOwnKey(fingerprint, ownKey, revokedKey));
        // The published version contains nothing else.
        assertSame(revokedKey, provider.mergeOwnKey(fingerprint, revokedKey, ownKey));

        byte[] mergedKey = provider.mergeOwnKey(fingerprint, changedKey, revokedKey);
        KeyRingInfo info = new KeyRingInfo(new PGPPublicKeyRing(mergedKey, new BcKeyFingerprintCalculator()));
        assertRevoked(info);
        assertTrue(info.getUserIds().contains("Alice"));
        // The order of the signatures may be another one now.
        assertSame(mergedKey, provider.mergeOwnKey(fingerprint, provider.mergeOwnKey(fingerprint, revokedKey, changedKey),
                        mergedKey));

        for (byte[] unusable : new byte[][] { otherKey, { 1, 2, 3 }, {} }) {
            assertSame(ownKey, provider.mergeOwnKey(fingerprint, ownKey, unusable));
            // Nobody would be able to use it.
            assertThrows(OpenPgpException.class, () -> provider.mergeOwnKey(fingerprint, unusable, ownKey));
        }
    }

    private static List<String> announceAndCopyNodes(OpenPgpManager manager, PepTestConnection connection,
                    PepTestConnection otherConnection) throws SmackException, XMPPException, InterruptedException,
                    IOException, PGPException, NoSuchAlgorithmException, NoSuchProviderException,
                    InvalidAlgorithmParameterException {
        manager.announceSupportAndPublish();
        otherConnection.nodes.clear();
        otherConnection.nodes.putAll(connection.nodes);
        return takePublishRequests(connection);
    }

    private static Set<ByteBuffer> getSignatures(PGPPublicKeyRing key) throws IOException {
        Set<ByteBuffer> signatures = new HashSet<>();
        for (PGPPublicKey publicKey : key) {
            for (Iterator<PGPSignature> it = publicKey.getSignatures(); it.hasNext();) {
                signatures.add(ByteBuffer.wrap(it.next().getEncoded()));
            }
        }
        return signatures;
    }

    private void publishBeforeItemsRequest(int number, String node, String item) {
        int[] requests = { 0 };
        connection.beforeItems = () -> {
            requests[0]++;
            if (requests[0] == number) {
                connection.nodes.put(node, item);
            }
        };
    }

    private List<String> takePublishRequests() {
        return takePublishRequests(connection);
    }

    private static List<String> takePublishRequests(PepTestConnection connection) {
        List<String> requests = connection.takeRequests();
        requests.removeIf(request -> !request.startsWith("publish "));
        return requests;
    }

    private static String getKeyNode(OpenPgpV4Fingerprint fingerprint) {
        return PUBLIC_KEYS + ":" + fingerprint;
    }

    private void setPublishedDates(String date) {
        connection.nodes.replaceAll((node, item) -> withDate(item, date));
    }

    private static String withDate(String item, String date) {
        return item.replaceAll("date='[^']*'", "date='" + date + "'");
    }

    private void setPublishedKey(byte[] publishedKey) {
        connection.nodes.put(getKeyNode(fingerprint), toItem(publishedKey));
    }

    private static String toItem(byte[] publishedKey) {
        return "<item id='1'><pubkey xmlns='urn:xmpp:openpgp:0'><data>" + Base64.encodeToString(publishedKey)
                        + "</data></pubkey></item>";
    }

    private static void assertRevoked(KeyRingInfo info) {
        PGPPublicKey primaryKey = info.getKeys().getPrimaryKey().getPGPPublicKey();
        assertTrue(primaryKey.hasRevocation());
        // Do not use KeyRingInfo.getRevocationState(), as it only considers the newest signature. This may also be the one of a
        // User ID that was added after the revocation.
        assertFalse(info.isKeyValidlyBound(primaryKey.getKeyIdentifier()));
    }

    private PGPPublicKeyRing getPublishedKey() throws SmackException, XMPPException, InterruptedException, IOException {
        PubkeyElement element = OpenPgpPubSubUtil.fetchPubkey(connection, null, fingerprint);
        try {
            return new PGPPublicKeyRing(element.getDataElement().getPubKeyBytes(), new BcKeyFingerprintCalculator());
        } catch (OpenPgpException e) {
            throw new IOException(e);
        }
    }

    private Date getAnnouncedDate(OpenPgpV4Fingerprint fingerprint) throws SmackException, XMPPException,
                    InterruptedException {
        return OpenPgpPubSubUtil.fetchPubkeysList(connection).getMetadata().get(fingerprint).getDate();
    }
}
