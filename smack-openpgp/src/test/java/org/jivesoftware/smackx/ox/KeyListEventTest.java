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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.InvalidAlgorithmParameterException;
import java.security.NoSuchAlgorithmException;
import java.security.NoSuchProviderException;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.parsing.SmackParsingException;
import org.jivesoftware.smack.roster.Roster;
import org.jivesoftware.smack.test.util.LogRecordCounter;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.PacketParserUtils;
import org.jivesoftware.smack.util.stringencoder.Base64;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.disco.ServiceDiscoveryManager;
import org.jivesoftware.smackx.ox.crypto.PainlessOpenPgpProvider;
import org.jivesoftware.smackx.ox.element.PublicKeysListElement;
import org.jivesoftware.smackx.ox.exception.MissingUserIdOnKeyException;
import org.jivesoftware.smackx.ox.internal.OpenPgpKeyUtil;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;
import org.jivesoftware.smackx.ox.store.filebased.FileBasedOpenPgpStore;
import org.jivesoftware.smackx.pep.PepEventListener;
import org.jivesoftware.smackx.pep.PepManager;

import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jxmpp.JxmppContext;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.EntityBareJid;
import org.jxmpp.jid.impl.JidCreate;

/**
 * Tests from whom events of the node with the list of public keys are processed. Every server is able to send such events.
 */
@Timeout(120)
public class KeyListEventTest extends SmackTestSuite {

    private static final String PUBLIC_KEYS = PepTestConnection.PUBLIC_KEYS;

    private static final EntityBareJid ALICE = JidCreate.entityBareFromOrThrowUnchecked("alice@example.net");

    @TempDir
    private Path directory;

    private PepTestConnection connection;
    private FileBasedOpenPgpStore store;
    private OpenPgpManager manager;

    private OpenPgpV4Fingerprint fingerprint;
    private byte[] certificate;

    /**
     * The JIDs whose contact was requested from the store.
     */
    private final Set<BareJid> requestedContacts = ConcurrentHashMap.newKeySet();

    private final BlockingQueue<BareJid> processedEvents = new LinkedBlockingQueue<>();

    @BeforeEach
    public void setUp() throws SmackException, IOException, XMPPException, InterruptedException, PGPException,
                    NoSuchAlgorithmException, NoSuchProviderException, InvalidAlgorithmParameterException {
        connection = new PepTestConnection();
        store = new FileBasedOpenPgpStore(directory.toFile()) {
            @Override
            public synchronized OpenPgpContact getOpenPgpContact(BareJid jid) {
                requestedContacts.add(jid);
                return super.getOpenPgpContact(jid);
            }
        };
        manager = OpenPgpManager.getInstanceFor(connection);
        manager.setOpenPgpProvider(new PainlessOpenPgpProvider(store));
        manager.announceSupportAndPublish();

        // The listeners are notified one after the other, hence this one tells when OpenPgpManager processed the event.
        PepManager.getInstanceFor(connection).addPepEventListener(PUBLIC_KEYS, PublicKeysListElement.class,
                        new PepEventListener<PublicKeysListElement>() {
                            @Override
                            public void onPepEvent(EntityBareJid from, PublicKeysListElement event, String id,
                                            Message carrierMessage) {
                                processedEvents.add(from);
                            }

                            @Override
                            public void onPepEventWithoutPayload(EntityBareJid from, String id, Message carrierMessage) {
                                processedEvents.add(from);
                            }
                        });

        PGPSecretKeyRing key = store.generateKeyRing(ALICE);
        setKey(key);
        connection.takeRequests();
        requestedContacts.clear();
    }

    private void setKey(PGPSecretKeyRing key) throws IOException {
        fingerprint = OpenPgpKeyUtil.getFingerprint(key);
        certificate = key.toCertificate().getEncoded();
        connection.nodes.put(PUBLIC_KEYS, "<item id='1'>" + getList() + "</item>");
        connection.nodes.put(PUBLIC_KEYS + ":" + fingerprint, "<item id='1'><pubkey xmlns='urn:xmpp:openpgp:0'><data>"
                        + Base64.encodeToString(certificate) + "</data></pubkey></item>");
    }

    private String getList() {
        return "<public-keys-list xmlns='urn:xmpp:openpgp:0'><pubkey-metadata v4-fingerprint='" + fingerprint
                        + "' date='2026-01-01T00:00:00Z'/></public-keys-list>";
    }

    @ParameterizedTest
    @CsvSource({
        "true, none", "true, from", "true, ",
        "false, none", "false, from", "false, ",
    })
    public void eventOfUnknownSenderIsIgnoredTest(boolean hasPayload, String subscription) throws SmackException,
                    InterruptedException, IOException, XmlPullParserException, SmackParsingException, PGPException {
        loadRoster(subscription);

        receiveEvent(ALICE, hasPayload);

        assertEquals(Collections.emptyList(), connection.takeRequests());
        assertEquals(Collections.emptySet(), requestedContacts);
        assertFalse(Files.exists(directory.resolve(ALICE.toString())));
        assertTrue(store.getAnnouncedFingerprintsOf(ALICE).isEmpty());
    }

    @ParameterizedTest
    @CsvSource({ "true, to", "true, both", "false, to", "false, both" })
    public void eventOfContactIsProcessedTest(boolean hasPayload, String subscription) throws SmackException,
                    InterruptedException, IOException, XmlPullParserException, SmackParsingException, PGPException {
        loadRoster(subscription);

        receiveEvent(ALICE, hasPayload);

        assertKeyIsUpdated(ALICE, hasPayload);
    }

    /**
     * The events arrive before the result of the roster request was processed, and the application may not load the roster.
     *
     * @param hasPayload whether the event contains the list.
     * @throws SmackException if the test fails.
     * @throws InterruptedException if the test fails.
     * @throws IOException if the test fails.
     * @throws XmlPullParserException if the test fails.
     * @throws SmackParsingException if the test fails.
     * @throws PGPException if the test fails.
     */
    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    public void eventIsProcessedIfRosterIsNotLoadedTest(boolean hasPayload) throws SmackException, InterruptedException,
                    IOException, XmlPullParserException, SmackParsingException, PGPException {
        assertFalse(Roster.getInstanceFor(connection).isLoaded());

        receiveEvent(ALICE, hasPayload);

        assertKeyIsUpdated(ALICE, hasPayload);
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    @SuppressWarnings("JavaUtilDate")
    public void eventIsProcessedIfFingerprintWasAnnouncedTest(boolean hasPayload) throws SmackException,
                    InterruptedException, IOException, XmlPullParserException, SmackParsingException, PGPException {
        loadRoster(null);
        store.setAnnouncedFingerprintsOf(ALICE, Collections.singletonMap(fingerprint, new Date(0)));

        receiveEvent(ALICE, hasPayload);

        assertKeyIsUpdated(ALICE, hasPayload);
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    public void eventIsProcessedIfKeyIsKnownTest(boolean hasPayload) throws SmackException, InterruptedException,
                    IOException, XmlPullParserException, SmackParsingException, PGPException, NoSuchAlgorithmException,
                    NoSuchProviderException, InvalidAlgorithmParameterException, MissingUserIdOnKeyException {
        loadRoster(null);
        PGPSecretKeyRing otherKey = store.generateKeyRing(ALICE);
        store.importPublicKey(ALICE, otherKey.toCertificate());

        receiveEvent(ALICE, hasPayload);

        assertKeyIsUpdated(ALICE, hasPayload);
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    public void eventOfOwnAccountIsProcessedTest(boolean hasPayload) throws SmackException, InterruptedException,
                    IOException, XmlPullParserException, SmackParsingException, PGPException, NoSuchAlgorithmException,
                    NoSuchProviderException, InvalidAlgorithmParameterException {
        loadRoster(null);
        EntityBareJid ownJid = connection.getUser().asEntityBareJid();
        // The key of another client.
        setKey(store.generateKeyRing(ownJid));

        receiveEvent(ownJid, hasPayload);

        assertKeyIsUpdated(ownJid, hasPayload);
    }

    /**
     * The store may be implemented by the application. The remaining listeners have to be notified nevertheless.
     *
     * @param hasPayload whether the event contains the list.
     * @throws SmackException if the test fails.
     * @throws InterruptedException if the test fails.
     * @throws IOException if the test fails.
     * @throws XmlPullParserException if the test fails.
     * @throws SmackParsingException if the test fails.
     */
    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    public void throwingStoreDoesNotAffectOtherListenersTest(boolean hasPayload) throws SmackException,
                    InterruptedException, IOException, XmlPullParserException, SmackParsingException {
        manager.setOpenPgpProvider(new PainlessOpenPgpProvider(new FileBasedOpenPgpStore(directory.toFile()) {
            @Override
            public synchronized OpenPgpContact getOpenPgpContact(BareJid jid) {
                throw new IllegalStateException("Thrown by the test");
            }
        }));
        loadRoster("to");

        // This also waits for the other listener.
        receiveEvent(ALICE, hasPayload);
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    public void eventIsIgnoredWithoutProviderTest(boolean hasPayload) throws SmackException, InterruptedException,
                    IOException, XmlPullParserException, SmackParsingException {
        manager.setOpenPgpProvider(null);

        receiveEvent(ALICE, hasPayload);

        assertEquals(Collections.emptyList(), connection.takeRequests());
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    public void eventIsIgnoredWithoutStoreTest(boolean hasPayload) throws SmackException, InterruptedException,
                    IOException, XmlPullParserException, SmackParsingException {
        manager.setOpenPgpProvider(new PainlessOpenPgpProvider(store) {
            @Override
            public OpenPgpStore getStore() {
                return null;
            }
        });

        // Unchecked exceptions are caught and logged.
        try (LogRecordCounter counter = LogRecordCounter.attachTo(OpenPgpManager.class, Level.INFO)) {
            receiveEvent(ALICE, hasPayload);
            assertEquals(0, counter.getCount());
        }

        assertEquals(Collections.emptyList(), connection.takeRequests());
    }

    @Test
    public void featureIsAnnouncedWhileListeningTest() throws SmackException, IOException, XMPPException,
                    InterruptedException, PGPException, NoSuchAlgorithmException, NoSuchProviderException,
                    InvalidAlgorithmParameterException {
        PepTestConnection connection = new PepTestConnection();
        ServiceDiscoveryManager serviceDiscoveryManager = ServiceDiscoveryManager.getInstanceFor(connection);
        OpenPgpManager manager = OpenPgpManager.getInstanceFor(connection);
        manager.setOpenPgpProvider(new PainlessOpenPgpProvider(store));
        assertFalse(serviceDiscoveryManager.includesFeature(PUBLIC_KEYS + "+notify"));

        for (int i = 0; i < 2; i++) {
            manager.announceSupportAndPublish();
            assertTrue(serviceDiscoveryManager.includesFeature(PUBLIC_KEYS + "+notify"));

            manager.stopMetadataListener();
            assertFalse(serviceDiscoveryManager.includesFeature(PUBLIC_KEYS + "+notify"));
        }
    }

    /**
     * Load the roster.
     *
     * @param subscription the subscription of Alice, or <code>null</code> if she is not in the roster.
     * @throws SmackException if the test fails.
     * @throws InterruptedException if the test fails.
     */
    private void loadRoster(String subscription) throws SmackException, InterruptedException {
        connection.rosterItems = "<item jid='carol@example.net' subscription='both'/>";
        if (subscription != null) {
            connection.rosterItems += "<item jid='" + ALICE + "' subscription='" + subscription + "'/>";
        }
        Roster roster = Roster.getInstanceFor(connection);
        roster.reloadAndWait();
        assertTrue(roster.isLoaded());
    }

    private void receiveEvent(BareJid from, boolean hasPayload) throws IOException, XmlPullParserException,
                    SmackParsingException, InterruptedException {
        String item = hasPayload ? "<item id='1'>" + getList() + "</item>" : "<item id='1'/>";
        String message = "<message xmlns='jabber:client' type='headline' from='" + from + "' to='" + connection.getUser()
                        + "'><event xmlns='http://jabber.org/protocol/pubsub#event'><items node='" + PUBLIC_KEYS + "'>" + item
                        + "</items></event></message>";
        connection.processStanza(PacketParserUtils.parseStanza(PacketParserUtils.getParserFor(message), XmlEnvironment.EMPTY,
                        JxmppContext.getDefaultContext()));
        assertEquals(from, processedEvents.poll(30, TimeUnit.SECONDS));
    }

    private void assertKeyIsUpdated(BareJid owner, boolean hasPayload) throws IOException, PGPException {
        List<String> requests = connection.takeRequests();
        // The list is only requested if it was not part of the event.
        assertEquals(!hasPayload, requests.contains("items " + PUBLIC_KEYS));
        assertTrue(requests.contains("items " + PUBLIC_KEYS + ":" + fingerprint));

        assertEquals(Collections.singleton(fingerprint), store.getAnnouncedFingerprintsOf(owner).keySet());
        assertNotNull(store.getPublicKeyRing(owner, fingerprint));
        assertArrayEquals(certificate, store.getPublicKeyRing(owner, fingerprint).getEncoded());
    }
}
