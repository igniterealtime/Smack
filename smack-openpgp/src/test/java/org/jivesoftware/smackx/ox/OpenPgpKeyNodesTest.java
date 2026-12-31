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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.packet.StandardExtensionElement;
import org.jivesoftware.smack.packet.StanzaError;
import org.jivesoftware.smack.provider.ExtensionElementProvider;
import org.jivesoftware.smack.provider.ProviderManager;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.stringencoder.Base64;

import org.jivesoftware.smackx.ox.crypto.OpenPgpProvider;
import org.jivesoftware.smackx.ox.element.PubkeyElement;
import org.jivesoftware.smackx.ox.element.PublicKeysListElement;
import org.jivesoftware.smackx.ox.exception.OpenPgpException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jxmpp.jid.EntityBareJid;
import org.jxmpp.jid.impl.JidCreate;

/**
 * Tests {@link OpenPgpKeyNodes} with keys that are no OpenPGP keys, as only the provider looks at them.
 */
public class OpenPgpKeyNodesTest extends SmackTestSuite {

    private static final EntityBareJid ALICE = JidCreate.entityBareFromOrThrowUnchecked("alice@example.org");

    private static final OpenPgpV4Fingerprint FINGERPRINT = OpenPgpV4Fingerprint.from("0123456789ABCDEF0123456789ABCDEF01234567");
    private static final OpenPgpV4Fingerprint OTHER_FINGERPRINT = OpenPgpV4Fingerprint.from("DEADBEEFDEADBEEFDEADBEEFDEADBEEFDEADBEEF");
    private static final String LIST_NODE = PepTestConnection.PUBLIC_KEYS;
    private static final String KEY_NODE = LIST_NODE + ":" + FINGERPRINT;
    private static final String OTHER_KEY_NODE = LIST_NODE + ":" + OTHER_FINGERPRINT;

    private static final byte[] KEY = { (byte) 0x98, 1, 2, 3 };
    private static final byte[] OTHER_VERSION = { (byte) 0x98, 3, 2, 1 };

    private static final String OLD_DATE = "2018-03-01T15:26:12.000+00:00";
    private static final String OLD_ENTRY = entry(FINGERPRINT, OLD_DATE);
    private static final String OTHER_ENTRIES = entry(OTHER_FINGERPRINT, OLD_DATE)
                    + "<pubkey-metadata v6-fingerprint='" + FINGERPRINT + "0123456789ABCDEF01234567' date='" + OLD_DATE + "'/>"
                    + "<pubkey-metadata v4-fingerprint='1357B01865B2503C18453D208CAC2A9678548E35' date='yesterday'/>"
                    + "<foo xmlns='urn:example:foo'>bar</foo>";

    private final TestProvider provider = new TestProvider();

    private PepTestConnection connection;
    private OpenPgpKeyNodes keyNodes;

    @BeforeEach
    public void setUp() throws SmackException, IOException, XMPPException, InterruptedException {
        connection = new PepTestConnection();
        keyNodes = new OpenPgpKeyNodes(connection);
    }

    @Test
    public void announceAndFetchTest() throws SmackException, XMPPException, InterruptedException, OpenPgpException {
        assertNull(keyNodes.fetchKeyList(null));
        assertNull(keyNodes.fetchKey(null, FINGERPRINT));

        assertTrue(keyNodes.announce(provider, FINGERPRINT, KEY));
        assertEquals(Arrays.asList("publish " + KEY_NODE, "publish " + LIST_NODE), takeWriteRequests("publish"));
        assertEquals("open", connection.getAccessModel(KEY_NODE));
        assertEquals("open", connection.getAccessModel(LIST_NODE));
        assertNull(provider.publishedKey);

        for (EntityBareJid owner : new EntityBareJid[] { null, ALICE }) {
            assertEquals(Collections.singleton(FINGERPRINT), keyNodes.fetchKeyList(owner).getMetadata().keySet());
            PubkeyElement key = keyNodes.fetchKey(owner, FINGERPRINT);
            assertArrayEquals(KEY, key.getDataElement().getPubKeyBytes());
        }

        takeWriteRequests();
        assertFalse(keyNodes.announce(provider, FINGERPRINT, KEY));
        // The same key, but another order of the signatures.
        provider.mergedKey = KEY;
        assertFalse(keyNodes.announce(provider, FINGERPRINT, OTHER_VERSION));
        assertArrayEquals(KEY, provider.publishedKey);
        assertEquals(Collections.emptyList(), takeWriteRequests());
    }

    @Test
    public void changedKeyIsPublishedTest() throws SmackException, XMPPException, InterruptedException, OpenPgpException {
        keyNodes.announce(provider, FINGERPRINT, KEY);
        connection.nodes.put(LIST_NODE, list(OLD_ENTRY));
        takeWriteRequests();

        byte[] mergedKey = { (byte) 0x98, 1, 2, 3, 3, 2, 1 };
        provider.mergedKey = mergedKey;
        assertTrue(keyNodes.announce(provider, FINGERPRINT, OTHER_VERSION));
        assertEquals(FINGERPRINT, provider.fingerprint);
        assertArrayEquals(OTHER_VERSION, provider.ownKey);
        assertArrayEquals(KEY, provider.publishedKey);
        assertEquals(Arrays.asList("publish " + KEY_NODE, "publish " + LIST_NODE), takeWriteRequests());
        assertArrayEquals(mergedKey, keyNodes.fetchKey(null, FINGERPRINT).getDataElement().getPubKeyBytes());
        // Otherwise nobody fetches it.
        assertFalse(connection.nodes.get(LIST_NODE).contains(OLD_DATE));
    }

    @Test
    public void abortedAttemptIsCompletedTest() throws SmackException, XMPPException, InterruptedException,
                    OpenPgpException {
        keyNodes.announce(provider, FINGERPRINT, KEY);
        for (String list : new String[] { null, "", "<item id='1'/>", list(""), list(OLD_ENTRY) }) {
            if (list == null) {
                connection.nodes.remove(LIST_NODE);
            } else {
                connection.nodes.put(LIST_NODE, list);
            }
            takeWriteRequests();
            assertTrue(keyNodes.announce(provider, FINGERPRINT, KEY), list);
            assertEquals(Collections.singletonList("publish " + LIST_NODE), takeWriteRequests("publish"), list);
            assertFalse(keyNodes.announce(provider, FINGERPRINT, KEY), list);
        }
    }

    @Test
    public void accessModelIsRepairedTest() throws SmackException, XMPPException, InterruptedException, OpenPgpException {
        keyNodes.announce(provider, FINGERPRINT, KEY);
        for (String node : new String[] { KEY_NODE, LIST_NODE }) {
            connection.setAccessModel(node, "presence");
            takeWriteRequests();
            assertTrue(keyNodes.announce(provider, FINGERPRINT, KEY));
            assertEquals("open", connection.getAccessModel(node));
            // The access model is changed first.
            assertEquals("configure " + node, takeWriteRequests().get(0));
            assertFalse(keyNodes.announce(provider, FINGERPRINT, KEY));
        }
    }

    @Test
    public void unusablePublishedKeyIsReplacedTest() throws SmackException, XMPPException, InterruptedException,
                    OpenPgpException {
        keyNodes.announce(provider, FINGERPRINT, KEY);
        String[] items = {
            "",
            "<item id='1'/>",
            "<item id='1'><foo xmlns='urn:example:foo'/></item>",
            "<item id='1'><pubkey xmlns='urn:xmpp:openpgp:0'/></item>",
            "<item id='1'><pubkey xmlns='urn:xmpp:openpgp:0'><data>-----BEGIN PGP</data></pubkey></item>",
        };
        for (String item : items) {
            connection.nodes.put(KEY_NODE, item);
            takeWriteRequests();
            assertTrue(keyNodes.announce(provider, FINGERPRINT, KEY), item);
            assertNull(provider.publishedKey);
            assertEquals(Arrays.asList("publish " + KEY_NODE, "publish " + LIST_NODE), takeWriteRequests(), item);
            assertArrayEquals(KEY, keyNodes.fetchKey(null, FINGERPRINT).getDataElement().getPubKeyBytes());
        }
    }

    @Test
    public void nothingIsPublishedIfKeyIsNotMergedTest() {
        connection.nodes.put(KEY_NODE, key(OTHER_VERSION));
        connection.setAccessModel(KEY_NODE, "presence");
        Map<String, String> nodes = new HashMap<>(connection.nodes);

        OpenPgpException exception = new OpenPgpException("Thrown by the test");
        provider.failure = exception;
        assertSame(exception, assertThrows(OpenPgpException.class, () -> keyNodes.announce(provider, FINGERPRINT, KEY)));

        IllegalStateException defect = new IllegalStateException("Thrown by the test");
        provider.defect = defect;
        assertSame(defect, assertThrows(OpenPgpException.class, () -> keyNodes.announce(provider, FINGERPRINT, KEY)).getCause());

        for (byte[] noKey : new byte[][] { null, {} }) {
            OpenPgpProvider defectiveProvider = new TestProvider() {
                @Override
                public byte[] mergeOwnKey(OpenPgpFingerprint fingerprint, byte[] ownKey, byte[] publishedKey) {
                    return noKey;
                }
            };
            assertThrows(OpenPgpException.class, () -> keyNodes.announce(defectiveProvider, FINGERPRINT, KEY));
        }

        assertEquals(Collections.emptyList(), takeWriteRequests());
        assertEquals(nodes, connection.nodes);
        assertEquals("presence", connection.getAccessModel(KEY_NODE));
    }

    @Test
    public void otherEntriesAreKeptTest() throws SmackException, XMPPException, InterruptedException, OpenPgpException {
        connection.nodes.put(LIST_NODE, list(OTHER_ENTRIES));
        List<StandardExtensionElement> unknownEntries = keyNodes.fetchKeyList(null).getUnknownEntries();
        assertEquals(3, unknownEntries.size());

        assertTrue(keyNodes.announce(provider, FINGERPRINT, KEY));
        PublicKeysListElement list = keyNodes.fetchKeyList(null);
        assertEquals(new HashSet<>(Arrays.asList(FINGERPRINT, OTHER_FINGERPRINT)), list.getMetadata().keySet());
        assertEquals(toXml(unknownEntries), toXml(list.getUnknownEntries()));

        assertTrue(keyNodes.withdraw(FINGERPRINT));
        list = keyNodes.fetchKeyList(null);
        assertEquals(Collections.singleton(OTHER_FINGERPRINT), list.getMetadata().keySet());
        assertEquals(toXml(unknownEntries), toXml(list.getUnknownEntries()));
        assertTrue(connection.nodes.get(LIST_NODE).contains(OLD_DATE));
    }

    /**
     * XEP-0373 § 4.2 does not allow that a fingerprint occurs more than once.
     *
     * @throws SmackException if the test fails.
     * @throws XMPPException if the test fails.
     * @throws InterruptedException if the test fails.
     * @throws OpenPgpException if the test fails.
     */
    @Test
    public void malformedEntryOfKeyIsReplacedTest() throws SmackException, XMPPException, InterruptedException,
                    OpenPgpException {
        connection.nodes.put(LIST_NODE, list(entry(FINGERPRINT, "yesterday")));
        assertTrue(keyNodes.announce(provider, FINGERPRINT, KEY));
        PublicKeysListElement list = keyNodes.fetchKeyList(null);
        assertEquals(Collections.singleton(FINGERPRINT), list.getMetadata().keySet());
        assertEquals(Collections.emptyList(), list.getUnknownEntries());

        connection.nodes.put(LIST_NODE, list(entry(FINGERPRINT, "yesterday")));
        assertTrue(keyNodes.withdraw(FINGERPRINT));
        assertEquals(Collections.emptyList(), keyNodes.fetchKeyList(null).getUnknownEntries());
    }

    @Test
    public void entryOfOtherClientIsKeptWhileKeyIsPublishedTest() throws SmackException, XMPPException,
                    InterruptedException, OpenPgpException {
        connection.nodes.put(LIST_NODE, list(""));
        int[] requests = { 0 };
        connection.beforeItems = () -> {
            // The key is published, and the list was already read once.
            if (!connection.nodes.getOrDefault(KEY_NODE, "").isEmpty() && requests[0]++ == 0) {
                connection.nodes.put(LIST_NODE, list(entry(OTHER_FINGERPRINT, OLD_DATE)));
            }
        };
        assertTrue(keyNodes.announce(provider, FINGERPRINT, KEY));
        assertEquals(1, requests[0]);
        assertEquals(new HashSet<>(Arrays.asList(FINGERPRINT, OTHER_FINGERPRINT)),
                        keyNodes.fetchKeyList(null).getMetadata().keySet());
    }

    @Test
    public void listIsDeletedWhileKeyIsPublishedTest() throws SmackException, XMPPException, InterruptedException,
                    OpenPgpException {
        connection.nodes.put(LIST_NODE, list(""));
        connection.setAccessModel(LIST_NODE, "open");
        int[] requests = { 0 };
        connection.beforeItems = () -> {
            if (!connection.nodes.getOrDefault(KEY_NODE, "").isEmpty() && requests[0]++ == 0) {
                connection.nodes.remove(LIST_NODE);
            }
        };
        assertTrue(keyNodes.announce(provider, FINGERPRINT, KEY));
        assertEquals("open", connection.getAccessModel(LIST_NODE));
        assertEquals(Collections.singleton(FINGERPRINT), keyNodes.fetchKeyList(null).getMetadata().keySet());
    }

    /**
     * The version of the other client could be a revocation.
     *
     * @throws SmackException if the test fails.
     * @throws XMPPException if the test fails.
     * @throws InterruptedException if the test fails.
     * @throws OpenPgpException if the test fails.
     */
    @Test
    public void concurrentlyPublishedKeyIsMergedTest() throws SmackException, XMPPException, InterruptedException,
                    OpenPgpException {
        byte[] revokedKey = { (byte) 0x98, 1, 2, 3, 4 };
        // The key is newer than the entry of the list, which can not be determined if there is no date.
        for (String pubkey : new String[] { "<pubkey date='2020-01-01T00:00:00Z' ", "<pubkey " }) {
            concurrentlyPublishedKeyIsMerged(revokedKey, key(revokedKey).replace("<pubkey ", pubkey));
        }
    }

    private void concurrentlyPublishedKeyIsMerged(byte[] revokedKey, String revokedKeyItem) throws SmackException, XMPPException,
                    InterruptedException, OpenPgpException {
        for (boolean isPublishedBefore : new boolean[] { false, true }) {
            for (boolean hasOwnChanges : new boolean[] { false, true }) {
                connection.nodes.clear();
                connection.nodes.put(LIST_NODE, list(OLD_ENTRY));
                if (isPublishedBefore) {
                    connection.nodes.put(KEY_NODE, key(OTHER_VERSION));
                }
                int[] requests = { 0 };
                connection.beforeItems = () -> {
                    // At the first request, the key was not read yet, or did not exist.
                    if (++requests[0] == 2) {
                        connection.nodes.put(KEY_NODE, revokedKeyItem);
                    }
                };
                byte[] mergedKey = hasOwnChanges ? new byte[] { (byte) 0x98, 5 } : revokedKey;
                TestProvider mergingProvider = new TestProvider() {
                    @Override
                    public byte[] mergeOwnKey(OpenPgpFingerprint fingerprint, byte[] ownKey, byte[] publishedKey) {
                        return Arrays.equals(publishedKey, revokedKey) ? mergedKey : ownKey;
                    }
                };
                takeWriteRequests();

                assertTrue(keyNodes.announce(mergingProvider, FINGERPRINT, KEY));
                connection.beforeItems = null;
                assertArrayEquals(mergedKey, keyNodes.fetchKey(null, FINGERPRINT).getDataElement().getPubKeyBytes());
                assertEquals(hasOwnChanges ? Arrays.asList("publish " + KEY_NODE, "publish " + LIST_NODE)
                                : Collections.singletonList("publish " + LIST_NODE), takeWriteRequests("publish"));
            }
        }
    }

    @Test
    public void unreadableListIsNotReplacedTest() {
        connection.nodes.put(LIST_NODE, "<item id='1'><foo xmlns='urn:example:foo'/></item>");
        connection.nodes.put(KEY_NODE, key(OTHER_VERSION));
        connection.setAccessModel(LIST_NODE, "presence");
        connection.setAccessModel(KEY_NODE, "presence");
        Map<String, String> nodes = new HashMap<>(connection.nodes);

        assertThrows(OpenPgpException.class, () -> keyNodes.announce(provider, FINGERPRINT, KEY));
        assertThrows(OpenPgpException.class, () -> keyNodes.announce(provider, OTHER_FINGERPRINT, KEY));
        assertThrows(OpenPgpException.class, () -> keyNodes.withdraw(FINGERPRINT));

        assertEquals(Collections.emptyList(), takeWriteRequests());
        assertEquals(nodes, connection.nodes);
        assertEquals("presence", connection.getAccessModel(LIST_NODE));
        assertEquals("presence", connection.getAccessModel(KEY_NODE));
    }

    /**
     * For example, the OpenPgpInitializer could be disabled.
     *
     * @throws SmackException if the test fails.
     * @throws XMPPException if the test fails.
     * @throws InterruptedException if the test fails.
     * @throws OpenPgpException if the test fails.
     */
    @Test
    public void parserIsNotRegisteredTest() throws SmackException, XMPPException, InterruptedException, OpenPgpException {
        keyNodes.announce(provider, FINGERPRINT, KEY);
        Map<String, String> nodes = new HashMap<>(connection.nodes);
        connection.takeRequests();

        for (String element : new String[] { PublicKeysListElement.ELEMENT, PubkeyElement.ELEMENT }) {
            ExtensionElementProvider<?> parser = ProviderManager.getExtensionProvider(element, PublicKeysListElement.NAMESPACE);
            ProviderManager.removeExtensionProvider(element, PublicKeysListElement.NAMESPACE);
            try {
                if (element.equals(PublicKeysListElement.ELEMENT)) {
                    assertThrows(IllegalStateException.class, () -> keyNodes.fetchKeyList(ALICE));
                    assertThrows(IllegalStateException.class, () -> keyNodes.withdraw(FINGERPRINT));
                } else {
                    assertThrows(IllegalStateException.class, () -> keyNodes.fetchKey(ALICE, FINGERPRINT));
                }
                assertThrows(IllegalStateException.class, () -> keyNodes.announce(provider, FINGERPRINT, KEY));
            } finally {
                ProviderManager.addExtensionProvider(element, PublicKeysListElement.NAMESPACE, parser);
            }
        }
        assertEquals(Collections.emptyList(), connection.takeRequests());
        assertEquals(nodes, connection.nodes);
    }

    @Test
    public void withdrawTest() throws SmackException, XMPPException, InterruptedException, OpenPgpException {
        assertFalse(keyNodes.withdraw(FINGERPRINT));

        keyNodes.announce(provider, FINGERPRINT, KEY);
        keyNodes.announce(provider, OTHER_FINGERPRINT, OTHER_VERSION);
        takeWriteRequests();

        // First the entry of the list, so that it never refers to a missing node.
        assertTrue(keyNodes.withdraw(FINGERPRINT));
        assertEquals(Arrays.asList("publish " + LIST_NODE, "delete " + KEY_NODE), takeWriteRequests());
        assertEquals(new HashSet<>(Arrays.asList(LIST_NODE, OTHER_KEY_NODE)), connection.nodes.keySet());
        assertEquals(Collections.singleton(OTHER_FINGERPRINT), keyNodes.fetchKeyList(null).getMetadata().keySet());

        String list = connection.nodes.get(LIST_NODE);
        assertFalse(keyNodes.withdraw(FINGERPRINT));
        assertEquals(list, connection.nodes.get(LIST_NODE));

        // A previous attempt was aborted.
        connection.nodes.put(KEY_NODE, key(KEY));
        takeWriteRequests();
        assertTrue(keyNodes.withdraw(FINGERPRINT));
        assertEquals(Collections.singletonList("delete " + KEY_NODE), takeWriteRequests());

        // Our contacts have to get to know that there is no key any more.
        assertTrue(keyNodes.withdraw(OTHER_FINGERPRINT));
        assertEquals(Collections.singleton(LIST_NODE), connection.nodes.keySet());
        PublicKeysListElement emptyList = keyNodes.fetchKeyList(null);
        assertNotNull(emptyList);
        assertTrue(emptyList.getMetadata().isEmpty());
    }

    @Test
    public void withdrawMakesListOpenTest() throws SmackException, XMPPException, InterruptedException, OpenPgpException {
        connection.nodes.put(LIST_NODE, list(OLD_ENTRY));
        connection.setAccessModel(LIST_NODE, "presence");
        assertTrue(keyNodes.withdraw(FINGERPRINT));
        assertEquals("open", connection.getAccessModel(LIST_NODE));
        assertEquals(Arrays.asList("configure " + LIST_NODE, "publish " + LIST_NODE), takeWriteRequests().subList(0, 2));
    }

    @Test
    public void nothingInNodeTest() throws SmackException, XMPPException, InterruptedException {
        for (String item : new String[] { "", "<item id='1'/>", "<item id='1'><foo xmlns='urn:example:foo'/></item>" }) {
            connection.nodes.put(LIST_NODE, item);
            connection.nodes.put(KEY_NODE, item);
            assertNull(keyNodes.fetchKeyList(ALICE), item);
            assertNull(keyNodes.fetchKey(ALICE, FINGERPRINT), item);
        }
    }

    @Test
    public void errorIsNotMistakenForMissingNodeTest() {
        connection.nodes.put(LIST_NODE, list(OLD_ENTRY));
        connection.errors.put(LIST_NODE, "resource-constraint");
        for (Request request : Arrays.<Request>asList(() -> keyNodes.fetchKeyList(null), () -> keyNodes.fetchKeyList(ALICE),
                        () -> keyNodes.announce(provider, FINGERPRINT, KEY), () -> keyNodes.withdraw(FINGERPRINT))) {
            XMPPException.XMPPErrorException exception = assertThrows(XMPPException.XMPPErrorException.class, request::send);
            assertEquals(StanzaError.Condition.resource_constraint, exception.getStanzaError().getCondition());
        }
        assertEquals(Collections.emptyList(), takeWriteRequests());
    }

    @Test
    public void invalidArgumentsTest() {
        assertThrows(IllegalArgumentException.class, () -> keyNodes.announce(provider, FINGERPRINT, new byte[0]));
        assertEquals(Collections.emptyList(), connection.takeRequests());
    }

    private List<String> takeWriteRequests(String... types) {
        List<String> allTypes = types.length > 0 ? Arrays.asList(types)
                        : Arrays.asList("create", "configure", "publish", "delete");
        List<String> requests = connection.takeRequests();
        requests.removeIf(request -> !allTypes.contains(request.substring(0, request.indexOf(' '))));
        return requests;
    }

    private static String toXml(List<StandardExtensionElement> elements) {
        StringBuilder xml = new StringBuilder();
        for (StandardExtensionElement element : elements) {
            xml.append(element.toXML());
        }
        return xml.toString();
    }

    private static String entry(OpenPgpV4Fingerprint fingerprint, String date) {
        return "<pubkey-metadata v4-fingerprint='" + fingerprint + "' date='" + date + "'/>";
    }

    private static String list(String entries) {
        return "<item id='1'><public-keys-list xmlns='urn:xmpp:openpgp:0'>" + entries + "</public-keys-list></item>";
    }

    private static String key(byte[] key) {
        return "<item id='1'><pubkey xmlns='urn:xmpp:openpgp:0'><data>" + Base64.encodeToString(key)
                        + "</data></pubkey></item>";
    }

    private interface Request {
        void send() throws SmackException, XMPPException, InterruptedException, OpenPgpException;
    }

    private static class TestProvider implements OpenPgpProvider {
        private OpenPgpException failure;
        private RuntimeException defect;
        private byte[] mergedKey;

        private OpenPgpFingerprint fingerprint;
        private byte[] ownKey;
        private byte[] publishedKey;

        @Override
        public OpenPgpMessage decryptAndOrVerify(OpenPgpDecryptionRequest request) {
            throw new AssertionError();
        }

        @Override
        public byte[] signAndEncrypt(OpenPgpEncryptionRequest request) {
            throw new AssertionError();
        }

        @Override
        public byte[] mergeOwnKey(OpenPgpFingerprint fingerprint, byte[] ownKey, byte[] publishedKey) throws OpenPgpException {
            if (defect != null) {
                throw defect;
            }
            if (failure != null) {
                throw failure;
            }
            this.fingerprint = fingerprint;
            this.ownKey = ownKey;
            this.publishedKey = publishedKey;
            return mergedKey != null ? mergedKey : ownKey;
        }
    }
}
