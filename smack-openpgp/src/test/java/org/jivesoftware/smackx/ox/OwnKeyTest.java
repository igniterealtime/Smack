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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.security.InvalidAlgorithmParameterException;
import java.security.NoSuchAlgorithmException;
import java.security.NoSuchProviderException;
import java.util.Collections;
import java.util.logging.Level;

import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.test.util.LogRecordCounter;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.jivesoftware.smackx.ox.crypto.PainlessOpenPgpProvider;
import org.jivesoftware.smackx.ox.exception.MissingUserIdOnKeyException;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;
import org.jivesoftware.smackx.ox.store.filebased.FileBasedOpenPgpStore;

import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.bouncycastle.openpgp.PGPSecretKeyRingCollection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jxmpp.jid.BareJid;
import org.pgpainless.PGPainless;
import org.pgpainless.key.OpenPgpV4Fingerprint;
import org.pgpainless.key.protection.SecretKeyRingProtector;

/**
 * Tests handling and publishing the own keys.
 */
public class OwnKeyTest extends SmackTestSuite {

    private static final SecretKeyRingProtector UNPROTECTED = SecretKeyRingProtector.unprotectedKeys();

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
        fingerprint = new OpenPgpV4Fingerprint(key);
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
        assertTrue(connection.nodes.containsKey(PepTestConnection.PUBLIC_KEYS + ":" + fingerprint));
        assertArrayEquals(key.toCertificate().getEncoded(), store.getPublicKeysOf(ownJid).getEncoded());
    }

    @Test
    public void noKeyTest() throws SmackException, IOException, PGPException {
        OpenPgpSelf self = manager.getOpenPgpSelf();
        assertFalse(self.hasSecretKeyAvailable());
        assertNull(self.getAnnouncedPublicKeys());
        assertNull(self.getTrustedAnnouncedKeys());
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

            store.importSecretKey(ownJid, PGPainless.modifyKeyRing(key).revoke(UNPROTECTED).done());
            assertTrue(manager.hasSecretKeysAvailable());
            manager.announceSupportAndPublish();
            assertEquals(1, counter.getCount());
        }
    }
}
