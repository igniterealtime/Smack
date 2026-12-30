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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.security.InvalidAlgorithmParameterException;
import java.security.NoSuchAlgorithmException;
import java.security.NoSuchProviderException;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.stringencoder.Base64;

import org.jivesoftware.smackx.ox.exception.MissingUserIdOnKeyException;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;
import org.jivesoftware.smackx.ox.store.filebased.FileBasedOpenPgpStore;

import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPPublicKeyRing;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.JidTestUtil;
import org.pgpainless.key.OpenPgpV4Fingerprint;
import org.pgpainless.key.info.KeyRingInfo;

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
        fingerprint = new OpenPgpV4Fingerprint(key);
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

    @Test
    public void announcedSubkeyTest() throws IOException, PGPException, MissingUserIdOnKeyException {
        store.importPublicKey(ALICE, key.toCertificate());
        OpenPgpV4Fingerprint fingerprintOfSubkey = new OpenPgpV4Fingerprint(new KeyRingInfo(key).getSigningSubkeys().get(0));

        Map<OpenPgpV4Fingerprint, Date> announcedFingerprints = new HashMap<>();
        announcedFingerprints.put(fingerprintOfSubkey, new Date());
        store.setAnnouncedFingerprintsOf(ALICE, announcedFingerprints);
        assertNull(alice.getAnnouncedPublicKeys());

        announcedFingerprints.put(fingerprint, new Date());
        store.setAnnouncedFingerprintsOf(ALICE, announcedFingerprints);
        assertEquals(1, alice.getAnnouncedPublicKeys().size());
        assertTrue(alice.getAnnouncedPublicKeys().contains(fingerprint.getKeyId()));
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
