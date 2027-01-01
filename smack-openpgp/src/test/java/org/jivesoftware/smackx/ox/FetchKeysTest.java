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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.security.InvalidAlgorithmParameterException;
import java.security.NoSuchAlgorithmException;
import java.security.NoSuchProviderException;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;

import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.test.util.LogRecordCounter;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.stringencoder.Base64;

import org.jivesoftware.smackx.ox.exception.MissingUserIdOnKeyException;
import org.jivesoftware.smackx.ox.internal.OpenPgpKeyUtil;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;
import org.jivesoftware.smackx.ox.store.filebased.FileBasedOpenPgpStore;
import org.jivesoftware.smackx.ox.util.OpenPgpPubSubUtil;

import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPPublicKeyRing;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.JidTestUtil;
import org.jxmpp.util.XmppDateTime;
import org.pgpainless.PGPainless;
import org.pgpainless.key.info.KeyRingInfo;
import org.pgpainless.key.protection.SecretKeyRingProtector;

/**
 * Tests which keys of a contact are fetched.
 */
@SuppressWarnings("JavaUtilDate")
public class FetchKeysTest extends SmackTestSuite {

    private static final BareJid ALICE = JidTestUtil.BARE_JID_1;

    private static final String DATE = "2026-01-01T00:00:00.000Z";

    @TempDir
    private Path directory;

    private PepTestConnection connection;
    private OpenPgpStore store;
    private OpenPgpContact alice;

    private PGPSecretKeyRing key;
    private OpenPgpV4Fingerprint fingerprint;

    @BeforeEach
    public void setUp() throws SmackException, IOException, XMPPException, InterruptedException, PGPException,
                    NoSuchAlgorithmException, NoSuchProviderException, InvalidAlgorithmParameterException {
        connection = new PepTestConnection();
        store = new FileBasedOpenPgpStore(directory.toFile());
        alice = store.getOpenPgpContact(ALICE);
        key = store.generateKeyRing(ALICE);
        fingerprint = OpenPgpKeyUtil.getFingerprint(key);
    }

    @Test
    public void nodeWithOtherKeyTest() throws SmackException, XMPPException, InterruptedException, IOException,
                    PGPException, NoSuchAlgorithmException, NoSuchProviderException, InvalidAlgorithmParameterException {
        PGPSecretKeyRing otherKey = store.generateKeyRing(ALICE);
        announce(DATE, fingerprint);
        publish(fingerprint, otherKey.toCertificate());

        alice.updateKeys(connection);

        assertNull(store.getPublicKeysOf(ALICE));
        assertEquals(Collections.singleton(fingerprint), alice.getUnfetchableKeys().keySet());
    }

    /**
     * The first key can not be used, but this must not affect the second one.
     *
     * @throws SmackException if the test fails.
     * @throws XMPPException if the test fails.
     * @throws InterruptedException if the test fails.
     * @throws IOException if the test fails.
     * @throws PGPException if the test fails.
     */
    @Test
    public void nodeWithoutKeyTest() throws SmackException, XMPPException, InterruptedException, IOException,
                    PGPException {
        OpenPgpV4Fingerprint otherFingerprint = OpenPgpV4Fingerprint.from("0000000000000000000000000000000000000001");
        for (String content : new String[] { "", "<data/>", "<data>!!!</data>" }) {
            announce(DATE, otherFingerprint, fingerprint);
            connection.nodes.put(PepTestConnection.PUBLIC_KEYS + ":" + otherFingerprint,
                            "<item id='1'><pubkey xmlns='urn:xmpp:openpgp:0'>" + content + "</pubkey></item>");
            publish(fingerprint, key.toCertificate());

            alice = new OpenPgpContact(ALICE, store);
            alice.updateKeys(connection);

            assertKeyRequests(otherFingerprint, fingerprint);
            assertEquals(Collections.singleton(otherFingerprint), alice.getUnfetchableKeys().keySet());
            assertEquals(1, alice.getAnnouncedPublicKeys().size());
            store.deletePublicKeyRing(ALICE, fingerprint);
        }
    }

    @Test
    public void announcedSubkeyTest() throws IOException, PGPException, MissingUserIdOnKeyException {
        store.importPublicKey(ALICE, key.toCertificate());
        OpenPgpV4Fingerprint fingerprintOfSubkey = OpenPgpV4Fingerprint.fromBytes(
                new KeyRingInfo(key).getSigningSubkeys().get(0).getPGPPublicKey().getFingerprint());

        Map<OpenPgpV4Fingerprint, Date> announcedFingerprints = new HashMap<>();
        announcedFingerprints.put(fingerprintOfSubkey, new Date());
        store.setAnnouncedFingerprintsOf(ALICE, announcedFingerprints);
        assertNull(alice.getAnnouncedPublicKeys());

        announcedFingerprints.put(fingerprint, new Date());
        store.setAnnouncedFingerprintsOf(ALICE, announcedFingerprints);
        assertEquals(1, alice.getAnnouncedPublicKeys().size());
        assertTrue(alice.getAnnouncedPublicKeys().contains(fingerprint.getKeyId()));
    }

    /**
     * The date is determined by the clock of the contact, which may be behind or ahead of the local one.
     *
     * @param date the date of the first version.
     * @param newDate the date of the second version.
     * @throws SmackException if the test fails.
     * @throws XMPPException if the test fails.
     * @throws InterruptedException if the test fails.
     * @throws IOException if the test fails.
     * @throws PGPException if the test fails.
     */
    @ParameterizedTest
    @CsvSource({
        "2020-01-01T00:00:00.000Z, 2020-01-01T00:00:00.001Z",
        "2100-01-01T00:00:00.000Z, 2100-01-01T00:00:01.000+01:00",
        // For example, because the clock was corrected.
        "2020-01-02T00:00:00.000Z, 2020-01-01T00:00:00.000Z",
    })
    public void newVersionIsFetchedOnceTest(String date, String newDate) throws SmackException, XMPPException,
                    InterruptedException, IOException, PGPException {
        announce(date, fingerprint);
        publish(fingerprint, key.toCertificate());
        alice.updateKeys(connection);
        assertKeyRequests(fingerprint);
        assertEquals(1, alice.getAnnouncedPublicKeys().size());

        alice.updateKeys(connection);
        assertKeyRequests();

        // The dates also have to be the same after they were read from the file.
        store = new FileBasedOpenPgpStore(directory.toFile());
        alice = store.getOpenPgpContact(ALICE);
        alice.updateKeys(connection);
        assertKeyRequests();

        PGPSecretKeyRing revokedKey = PGPainless.modifyKeyRing(key).revoke(SecretKeyRingProtector.unprotectedKeys()).done().getPGPSecretKeyRing();
        announce(newDate, fingerprint);
        publish(fingerprint, revokedKey.toCertificate());
        alice.updateKeys(connection);
        assertKeyRequests(fingerprint);
        assertArrayEquals(revokedKey.toCertificate().getEncoded(), store.getPublicKeysOf(ALICE).getEncoded());

        alice.updateKeys(connection);
        assertKeyRequests();
    }

    /**
     * Smack 4.5.1 stored the local time of the request, also if the key could not be imported.
     *
     * @throws SmackException if the test fails.
     * @throws XMPPException if the test fails.
     * @throws InterruptedException if the test fails.
     * @throws IOException if the test fails.
     * @throws PGPException if the test fails.
     * @throws ParseException if the test fails.
     */
    @Test
    public void localFetchDateIsIgnoredTest() throws SmackException, XMPPException, InterruptedException, IOException,
                    PGPException, ParseException {
        announce(DATE, fingerprint);
        publish(fingerprint, key.toCertificate());
        for (Date fetchDate : new Date[] { new Date(), XmppDateTime.parseDate(DATE) }) {
            store.setPublicKeyFetchDates(ALICE, Collections.singletonMap(fingerprint, fetchDate));
            alice.updateKeys(connection);
            assertKeyRequests(fingerprint);
            assertEquals(1, alice.getAnnouncedPublicKeys().size());
            store.deletePublicKeyRing(ALICE, fingerprint);
        }
    }

    @Test
    public void failedKeyIsRequestedAgainTest() throws SmackException, XMPPException, InterruptedException, IOException,
                    PGPException {
        String node = PepTestConnection.PUBLIC_KEYS + ":" + fingerprint;
        String dates = "2026-01-0%dT00:00:00.000Z";
        int day = 1;
        for (boolean isRetryAfterDelay : new boolean[] { false, true }) {
            // The key is malformed, the node is empty, and the server returns an error.
            for (int i = 0; i < 3; i++) {
                alice.retryDelayNanos = Long.MAX_VALUE;
                announce(String.format(dates, day), fingerprint);
                if (i == 0) {
                    publish(fingerprint, new byte[] { 1, 2, 3 });
                } else {
                    connection.nodes.put(node, "");
                }
                if (i == 2) {
                    connection.errors.put(node, "remote-server-timeout");
                }

                alice.updateKeys(connection);
                assertKeyRequests(fingerprint);
                assertEquals(Collections.singleton(fingerprint), alice.getUnfetchableKeys().keySet());
                assertTrue(store.getPublicKeyFetchDates(ALICE).isEmpty());

                connection.errors.clear();
                publish(fingerprint, key.toCertificate());
                alice.updateKeys(connection);
                assertKeyRequests();
                assertEquals(Collections.singleton(fingerprint), alice.getUnfetchableKeys().keySet());

                if (isRetryAfterDelay) {
                    alice.retryDelayNanos = 0;
                } else {
                    day++;
                    announce(String.format(dates, day), fingerprint);
                }
                alice.updateKeys(connection);
                assertKeyRequests(fingerprint);
                assertTrue(alice.getUnfetchableKeys().isEmpty());
                assertEquals(1, alice.getAnnouncedPublicKeys().size());

                store.deletePublicKeyRing(ALICE, fingerprint);
                store.setPublicKeyFetchDates(ALICE, null);
            }
        }
    }

    @Test
    public void withdrawnKeyIsNoLongerUnfetchableTest() throws SmackException, XMPPException, InterruptedException,
                    IOException {
        announce(DATE, fingerprint);
        alice.updateKeys(connection);
        assertEquals(Collections.singleton(fingerprint), alice.getUnfetchableKeys().keySet());

        announce(DATE);
        alice.updateKeys(connection);
        assertTrue(alice.getUnfetchableKeys().isEmpty());
    }

    /**
     * The keys of a contact can be updated because of a message and a PubSub event at the same time.
     *
     * @throws SmackException if the test fails.
     * @throws XMPPException if the test fails.
     * @throws InterruptedException if the test fails.
     * @throws IOException if the test fails.
     */
    @Test
    public void fetchDatesOfOtherUpdateAreKeptTest() throws SmackException, XMPPException, InterruptedException,
                    IOException {
        OpenPgpV4Fingerprint otherFingerprint = OpenPgpV4Fingerprint.from("DEADBEEFDEADBEEFDEADBEEFDEADBEEFDEADBEEF");
        announce(DATE, fingerprint);
        publish(fingerprint, key.toCertificate());
        connection.beforeItems = () -> {
            try {
                store.setPublicKeyFetchDates(ALICE, Collections.singletonMap(otherFingerprint, new Date(0)));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        };

        alice.updateKeys(connection);

        Set<OpenPgpV4Fingerprint> expected = new HashSet<>(Arrays.asList(fingerprint, otherFingerprint));
        assertEquals(expected, store.getPublicKeyFetchDates(ALICE).keySet());
    }

    @Test
    public void tooManyKeysTest() throws SmackException, XMPPException, InterruptedException, IOException {
        announce(DATE, createFingerprints(32));
        alice.updateKeys(connection);
        assertEquals(33, connection.takeRequests().stream().filter(request -> request.startsWith("info ")).count());
        assertEquals(32, store.getAnnouncedFingerprintsOf(ALICE).size());

        // Neither fetch those keys, nor forget the ones that were announced before.
        announce(DATE, createFingerprints(33));
        assertThrows(IOException.class, () -> alice.updateKeys(connection));
        assertKeyRequests();
        assertEquals(32, store.getAnnouncedFingerprintsOf(ALICE).size());
        assertEquals(32, alice.getUnfetchableKeys().size());
    }

    private static OpenPgpV4Fingerprint[] createFingerprints(int number) {
        OpenPgpV4Fingerprint[] fingerprints = new OpenPgpV4Fingerprint[number];
        for (int i = 0; i < number; i++) {
            fingerprints[i] = OpenPgpV4Fingerprint.from(String.format("%040X", i));
        }
        return fingerprints;
    }

    @Test
    public void sizeOfKeyIsLimitedTest() throws SmackException, XMPPException, InterruptedException, IOException,
                    PGPException {
        byte[] certificate = key.toCertificate().getEncoded();
        int maximumSize = 1024 * 1024 / 4 * 3;
        announce("2026-01-01T00:00:00Z", fingerprint);
        // Whatever follows the key is ignored.
        publish(fingerprint, Arrays.copyOf(certificate, maximumSize + 1));
        alice.updateKeys(connection);
        assertEquals(Collections.singleton(fingerprint), alice.getUnfetchableKeys().keySet());
        assertNull(store.getPublicKeysOf(ALICE));

        announce("2026-01-02T00:00:00Z", fingerprint);
        publish(fingerprint, Arrays.copyOf(certificate, maximumSize));
        alice.updateKeys(connection);
        assertTrue(alice.getUnfetchableKeys().isEmpty());
        assertArrayEquals(certificate, store.getPublicKeysOf(ALICE).getEncoded());
    }

    @Test
    public void durationOfUpdateIsLimitedTest() throws SmackException, XMPPException, InterruptedException, IOException,
                    PGPException, NoSuchAlgorithmException, NoSuchProviderException, InvalidAlgorithmParameterException {
        PGPSecretKeyRing otherKey = store.generateKeyRing(ALICE);
        OpenPgpV4Fingerprint otherFingerprint = OpenPgpKeyUtil.getFingerprint(otherKey);
        announce(DATE, fingerprint, otherFingerprint);
        publish(fingerprint, key.toCertificate());
        publish(otherFingerprint, otherKey.toCertificate());

        long maxUpdateNanos = alice.maxUpdateNanos;
        connection.beforeItems = () -> alice.maxUpdateNanos = 0;
        alice.updateKeys(connection);
        assertNull(store.getPublicKeysOf(ALICE));

        connection.takeRequests();
        connection.beforeItems = () -> {
            // The first request is the one for the list, and the second one is the one for the first key.
            alice.maxUpdateNanos = alice.maxUpdateNanos == 0 ? maxUpdateNanos : 0;
        };
        alice.updateKeys(connection);
        assertEquals(1, store.getPublicKeysOf(ALICE).size());

        // The next update continues with the remaining key.
        connection.takeRequests();
        connection.beforeItems = null;
        alice.maxUpdateNanos = maxUpdateNanos;
        OpenPgpV4Fingerprint remainingFingerprint = store.getPublicKeyRing(ALICE, fingerprint) == null ? fingerprint : otherFingerprint;
        alice.updateKeys(connection);
        assertKeyRequests(remainingFingerprint);
        assertEquals(2, store.getPublicKeysOf(ALICE).size());
    }

    /**
     * The contact determines how many keys can not be fetched, and how often this happens.
     *
     * @throws SmackException if the test fails.
     * @throws XMPPException if the test fails.
     * @throws InterruptedException if the test fails.
     * @throws IOException if the test fails.
     */
    @Test
    public void unfetchableKeysAreNotLoggedAsWarningTest() throws SmackException, XMPPException, InterruptedException,
                    IOException {
        OpenPgpV4Fingerprint[] fingerprints = createFingerprints(4);
        announce(DATE, fingerprints);
        publish(fingerprints[1], new byte[] { 1, 2, 3 });
        publish(fingerprints[2], key.toCertificate());
        connection.nodes.put(PepTestConnection.PUBLIC_KEYS + ":" + fingerprints[3], "");
        connection.errors.put(PepTestConnection.PUBLIC_KEYS + ":" + fingerprints[3], "forbidden");

        try (LogRecordCounter counter = LogRecordCounter.attachTo(OpenPgpContact.class, Level.INFO)) {
            alice.updateKeys(connection);
            assertEquals(4, alice.getUnfetchableKeys().size());
            assertEquals(0, counter.getCount());
        }
    }

    /**
     * The contact can publish anything.
     *
     * @throws SmackException if the test fails.
     * @throws XMPPException if the test fails.
     * @throws InterruptedException if the test fails.
     * @throws IOException if the test fails.
     */
    @Test
    public void unexpectedPayloadTest() throws SmackException, XMPPException, InterruptedException, IOException {
        String[] items = {
            "<item id='1'/>",
            "<item id='1'><unknown xmlns='https://example.org'/></item>",
            "<item id='1'><secretkey xmlns='urn:xmpp:openpgp:0'>AAAA</secretkey></item>",
        };
        for (String item : items) {
            connection.nodes.put(PepTestConnection.PUBLIC_KEYS, item);
            assertNull(OpenPgpPubSubUtil.fetchPubkeysList(connection, ALICE));
            alice.updateKeys(connection);

            connection.nodes.put(PepTestConnection.PUBLIC_KEYS + ":" + fingerprint, item);
            assertNull(OpenPgpPubSubUtil.fetchPubkey(connection, ALICE, fingerprint));
        }
    }

    /**
     * Assert which keys were requested since this method was called the last time.
     *
     * @param fingerprints the fingerprints of the keys.
     */
    private void assertKeyRequests(OpenPgpV4Fingerprint... fingerprints) {
        List<String> expected = new ArrayList<>();
        expected.add("items " + PepTestConnection.PUBLIC_KEYS);
        for (OpenPgpV4Fingerprint fingerprint : fingerprints) {
            expected.add("items " + PepTestConnection.PUBLIC_KEYS + ":" + fingerprint);
        }
        List<String> requests = connection.takeRequests();
        requests.removeIf(request -> !request.startsWith("items "));
        assertEquals(expected, requests);
    }

    private void announce(String date, OpenPgpV4Fingerprint... fingerprints) {
        StringBuilder list = new StringBuilder("<item id='1'><public-keys-list xmlns='urn:xmpp:openpgp:0'>");
        for (OpenPgpV4Fingerprint fingerprint : fingerprints) {
            list.append("<pubkey-metadata v4-fingerprint='").append(fingerprint)
                            .append("' date='").append(date).append("'/>");
        }
        list.append("</public-keys-list></item>");
        connection.nodes.put(PepTestConnection.PUBLIC_KEYS, list.toString());
    }

    private void publish(OpenPgpV4Fingerprint fingerprint, PGPPublicKeyRing certificate) throws IOException {
        publish(fingerprint, certificate.getEncoded());
    }

    private void publish(OpenPgpV4Fingerprint fingerprint, byte[] key) {
        connection.nodes.put(PepTestConnection.PUBLIC_KEYS + ":" + fingerprint,
                        "<item id='1'><pubkey xmlns='urn:xmpp:openpgp:0'><data>" + Base64.encodeToString(key)
                        + "</data></pubkey></item>");
    }
}
