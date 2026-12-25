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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.stringencoder.Base64;

import org.jivesoftware.smackx.ox.crypto.OpenPgpProvider;
import org.jivesoftware.smackx.ox.crypto.PainlessOpenPgpProvider;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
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
import org.pgpainless.PGPainless;
import org.pgpainless.algorithm.DocumentSignatureType;
import org.pgpainless.encryption_signing.EncryptionStream;
import org.pgpainless.encryption_signing.ProducerOptions;
import org.pgpainless.encryption_signing.SigningOptions;
import org.pgpainless.key.OpenPgpV4Fingerprint;

/**
 * Tests that messages and keys of others can not do any harm.
 */
public class InvalidInputTest extends SmackTestSuite {

    private static final BareJid ALICE = JidTestUtil.BARE_JID_1;
    private static final BareJid BOB = JidTestUtil.BARE_JID_2;

    @TempDir
    private Path directory;

    private DummyConnection connection;
    private OpenPgpStore aliceStore;
    private OpenPgpStore bobStore;
    private OpenPgpProvider bobProvider;
    private PGPPublicKeyRing aliceCertificate;

    @BeforeEach
    public void setUp() throws Exception {
        connection = new DummyConnection();
        // Nobody answers the attempt to look up further keys.
        connection.setReplyTimeout(100);
        connection.connect().login();
        TopLevelStreamElement sentPacket;
        do {
            sentPacket = connection.getSentPacket(0);
        } while (sentPacket != null);

        aliceStore = new FileBasedOpenPgpStore(directory.resolve("alice").toFile());
        bobStore = new FileBasedOpenPgpStore(directory.resolve("bob").toFile());
        bobProvider = new PainlessOpenPgpProvider(bobStore);

        PGPSecretKeyRing aliceKey = aliceStore.generateKeyRing(ALICE);
        PGPSecretKeyRing bobKey = bobStore.generateKeyRing(BOB);
        aliceCertificate = aliceKey.toCertificate();

        aliceStore.importSecretKey(ALICE, aliceKey);
        bobStore.importSecretKey(BOB, bobKey);
        for (OpenPgpStore store : new OpenPgpStore[] { aliceStore, bobStore }) {
            importCertificate(store, ALICE, aliceCertificate);
            importCertificate(store, BOB, bobKey.toCertificate());
        }
    }

    /**
     * The sender chooses the number of signatures.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void missingKeysAreFetchedOnceTest() throws Exception {
        List<PGPSecretKeyRing> unknownKeys = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            unknownKeys.add(aliceStore.generateKeyRing(ALICE));
        }
        // Keys that are generated after the creation of the options are considered to be not yet valid.
        SigningOptions signingOptions = new SigningOptions();
        for (PGPSecretKeyRing unknownKey : unknownKeys) {
            signingOptions.addInlineSignature(bobStore.getKeyRingProtector(), unknownKey,
                    DocumentSignatureType.BINARY_DOCUMENT);
        }
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        EncryptionStream signingStream = PGPainless.encryptAndOrSign()
                .onOutputStream(message)
                .withOptions(ProducerOptions.sign(signingOptions).setAsciiArmor(false));
        signingStream.write("Hello World!".getBytes(StandardCharsets.UTF_8));
        signingStream.close();

        OpenPgpContact contact = bobStore.getOpenPgpContact(ALICE);
        OpenPgpContact firstSender = new OpenPgpMessageSender(contact);
        OpenPgpContact secondSender = new OpenPgpMessageSender(contact);

        OpenPgpMessage decrypted = decryptAsBob(message.toByteArray(), firstSender);
        assertTrue(decrypted.getMetadata().isSigned());
        assertFalse(decrypted.getMetadata().isVerified());
        assertNotNull(connection.getSentPacket(0));
        assertNull(connection.getSentPacket(0));

        // This message was received before the previous request, hence it must not wait for the timeout again.
        decrypted = decryptAsBob(message.toByteArray(), secondSender);
        assertFalse(decrypted.getMetadata().isVerified());
        assertNull(connection.getSentPacket(0));

        // The server may respond again.
        decrypted = decryptAsBob(message.toByteArray(), new OpenPgpMessageSender(contact));
        assertFalse(decrypted.getMetadata().isVerified());
        assertNotNull(connection.getSentPacket(0));
    }

    private OpenPgpMessage decryptAsBob(byte[] message, OpenPgpContact sender) throws IOException, PGPException {
        OpenPgpElement element = new OpenPgpElement(Base64.encodeToString(message));
        return bobProvider.decryptAndOrVerify(connection, element, new OpenPgpSelf(BOB, bobStore), sender);
    }

    @SuppressWarnings("JavaUtilDate")
    private static void importCertificate(OpenPgpStore store, BareJid owner, PGPPublicKeyRing certificate)
            throws Exception {
        OpenPgpV4Fingerprint fingerprint = new OpenPgpV4Fingerprint(certificate);
        store.importPublicKey(owner, certificate);
        store.setAnnouncedFingerprintsOf(owner, Collections.singletonMap(fingerprint, new Date()));
        store.getOpenPgpContact(owner).trust(fingerprint);
    }
}
