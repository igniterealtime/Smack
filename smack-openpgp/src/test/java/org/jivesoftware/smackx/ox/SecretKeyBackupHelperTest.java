/*
 *
 * Copyright 2018-2020 Paul Schaub.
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.InvalidAlgorithmParameterException;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;

import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.jivesoftware.smackx.ox.crypto.PainlessOpenPgpProvider;
import org.jivesoftware.smackx.ox.element.SecretkeyElement;
import org.jivesoftware.smackx.ox.exception.InvalidBackupCodeException;
import org.jivesoftware.smackx.ox.exception.MissingOpenPgpKeyException;
import org.jivesoftware.smackx.ox.exception.MissingUserIdOnKeyException;
import org.jivesoftware.smackx.ox.store.filebased.FileBasedOpenPgpStore;
import org.jivesoftware.smackx.ox.util.SecretKeyBackupHelper;

import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.bouncycastle.openpgp.PGPSecretKeyRingCollection;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.impl.JidCreate;
import org.pgpainless.PGPainless;
import org.pgpainless.key.OpenPgpV4Fingerprint;

public class SecretKeyBackupHelperTest extends SmackTestSuite {

    private static File basePath;

    @BeforeAll
    public static void createTemptDir() throws IOException {
        basePath = Files.createTempDirectory("ox_secret_keys_").toFile();
    }

    @Test
    public void backupPasswordGenerationTest() {
        final String alphabet = "123456789ABCDEFGHIJKLMNPQRSTUVWXYZ";

        OpenPgpSecretKeyBackupPassphrase backupCode = SecretKeyBackupHelper.generateBackupPassword();
        assertEquals(29, backupCode.length());
        for (int i = 0; i < backupCode.length(); i++) {
            if ((i + 1) % 5 == 0) {
                assertEquals('-', backupCode.charAt(i));
            } else {
                assertTrue(alphabet.indexOf(backupCode.charAt(i)) != -1);
            }
        }
    }

    @Test
    public void createAndDecryptSecretKeyElementTest()
            throws PGPException, NoSuchAlgorithmException, InvalidAlgorithmParameterException,
            IOException, MissingUserIdOnKeyException, MissingOpenPgpKeyException, InvalidBackupCodeException {

        // Prepare store and provider and so on...
        FileBasedOpenPgpStore store = new FileBasedOpenPgpStore(basePath);
        PainlessOpenPgpProvider provider = new PainlessOpenPgpProvider(store);

        // Generate and import key
        PGPSecretKeyRing secretKeys = PGPainless.getInstance().generateKey()
                .simpleEcKeyRing("xmpp:alice@wonderland.lit").getPGPSecretKeyRing();
        BareJid jid = JidCreate.bareFrom("alice@wonderland.lit");
        provider.getStore().importSecretKey(jid, secretKeys);

        // Create encrypted backup
        OpenPgpSecretKeyBackupPassphrase backupCode = SecretKeyBackupHelper.generateBackupPassword();
        SecretkeyElement element = SecretKeyBackupHelper.createSecretkeyElement(provider, jid,
                Collections.singleton(new OpenPgpV4Fingerprint(secretKeys)), backupCode);

        // Decrypt backup and compare
        PGPSecretKeyRing secretKeyRing = SecretKeyBackupHelper.restoreSecretKeyBackups(element, backupCode)
                .iterator().next();
        Assertions.assertArrayEquals(secretKeys.getEncoded(), secretKeyRing.getEncoded());
    }

    /**
     * Which exception PGPainless throws in case of a wrong passphrase depends on the garbage which results from decrypting
     * the session key.
     *
     * @param wrongBackupCode a backup code which causes a specific exception to be thrown by PGPainless.
     */
    @ParameterizedTest
    @ValueSource(strings = {
            // MissingDecryptionMethodException
            "NKQM-9HDY-4KEJ-5UUN-RAR2-WMH3",
            // UnacceptableAlgorithmException
            "QSHL-BQNB-L1UV-VUX9-AAXJ-DCAE",
            // ArrayIndexOutOfBoundsException
            "FZL6-4KM9-ASDI-FE9P-6P26-AG18",
    })
    public void wrongBackupCodeTest(String wrongBackupCode) {
        // The backup code of this element is ESRW-IN48-MRP3-WRSI-G745-VHX2.
        SecretkeyElement element = new SecretkeyElement(("wy4ECQMCiWX2nFjyokdgsJWZL68GzjPdo9WzY1DAEU1fOn+tbzbAaRDEgDltyufG0jQBOSgUzA7yfAoJx5n/0OJweK"
                + "UgPZEUZHvifcURN8m8IUJV5+vIa8vIV7voaeTUwNWh0p7G").getBytes(StandardCharsets.US_ASCII));

        assertThrows(InvalidBackupCodeException.class, () -> SecretKeyBackupHelper.restoreSecretKeyBackups(element,
                new OpenPgpSecretKeyBackupPassphrase(wrongBackupCode)));
    }

    @Test
    public void backupWithOtherContentTest() throws IOException, PGPException, InvalidBackupCodeException {
        PGPSecretKeyRing first = PGPainless.getInstance().generateKey().modernKeyRing("xmpp:alice@example.org")
                .getPGPSecretKeyRing();
        PGPSecretKeyRing second = PGPainless.getInstance().generateKey().modernKeyRing("xmpp:alice@example.org")
                .getPGPSecretKeyRing();
        byte[] certificate = first.toCertificate().getEncoded();
        OpenPgpSecretKeyBackupPassphrase backupCode = SecretKeyBackupHelper.generateBackupPassword();
        for (byte[] content : new byte[][] {
                OpenPgpPackets.concat(first.getEncoded(), certificate, second.getEncoded()),
                OpenPgpPackets.concat(certificate, first.getEncoded(), second.getEncoded()),
                OpenPgpPackets.concat(OpenPgpPackets.armor(first.getEncoded()), OpenPgpPackets.armor(second.getEncoded())),
        }) {
            SecretkeyElement element = SecretKeyBackupHelper.createSecretkeyElement(content, backupCode);
            PGPSecretKeyRingCollection keys = SecretKeyBackupHelper.restoreSecretKeyBackups(element, backupCode);
            assertEquals(2, keys.size());
            Assertions.assertArrayEquals(first.getEncoded(), keys.getSecretKeyRing(first.getPublicKey().getKeyID()).getEncoded());
            Assertions.assertArrayEquals(second.getEncoded(), keys.getSecretKeyRing(second.getPublicKey().getKeyID()).getEncoded());
        }
    }

    @Test
    public void backupWithInvalidBase64Test() {
        SecretkeyElement element = new SecretkeyElement("!!!".getBytes(StandardCharsets.UTF_8));
        OpenPgpSecretKeyBackupPassphrase backupCode = SecretKeyBackupHelper.generateBackupPassword();

        assertThrows(IOException.class, () -> SecretKeyBackupHelper.restoreSecretKeyBackups(element, backupCode));
    }

    @AfterAll
    public static void deleteDirs() throws IOException {
        org.apache.commons.io.FileUtils.deleteDirectory(basePath);
    }
}
