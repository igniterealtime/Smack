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

import static org.bouncycastle.util.Arrays.concatenate;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.InvalidAlgorithmParameterException;
import java.security.NoSuchAlgorithmException;
import java.security.NoSuchProviderException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.packet.StanzaError;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.jivesoftware.smackx.ox.crypto.PainlessOpenPgpProvider;
import org.jivesoftware.smackx.ox.exception.InvalidBackupCodeException;
import org.jivesoftware.smackx.ox.exception.MissingOpenPgpKeyException;
import org.jivesoftware.smackx.ox.exception.MissingUserIdOnKeyException;
import org.jivesoftware.smackx.ox.exception.NoBackupFoundException;
import org.jivesoftware.smackx.ox.internal.OpenPgpKeyUtil;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;
import org.jivesoftware.smackx.ox.store.filebased.FileBasedOpenPgpStore;
import org.jivesoftware.smackx.ox.util.SecretKeyBackupHelper;

import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.JidTestUtil;

/**
 * Tests the backup of the own secret keys on the server.
 */
public class SecretKeyServerBackupTest extends SmackTestSuite {

    private static final String NODE = PepTestConnection.SECRET_KEY;

    @TempDir
    private Path directory;

    private PepTestConnection connection;
    private OpenPgpManager manager;
    private OpenPgpStore store;
    private BareJid ownJid;

    @BeforeEach
    public void setUp() throws SmackException, IOException, XMPPException, InterruptedException {
        connection = new PepTestConnection();
        store = new FileBasedOpenPgpStore(directory.resolve("old").toFile());
        manager = OpenPgpManager.getInstanceFor(connection);
        manager.setOpenPgpProvider(new PainlessOpenPgpProvider(store));
        ownJid = manager.getJidOrThrow();
    }

    @Test
    public void nodeIsCreatedWithWhitelistAccessModelTest() throws SmackException, IOException, XMPPException,
                    InterruptedException, PGPException, NoSuchAlgorithmException, NoSuchProviderException,
                    InvalidAlgorithmParameterException, MissingUserIdOnKeyException, MissingOpenPgpKeyException,
                    InvalidBackupCodeException, NoBackupFoundException {
        PGPSecretKeyRing key = importKey();
        OpenPgpSecretKeyBackupPassphrase passphrase = manager.backupSecretKeyToServer(availableKeys -> availableKeys);
        assertEquals(Arrays.asList("info " + NODE, "create " + NODE, "configuration " + NODE, "publish " + NODE),
                        connection.takeRequests());
        assertEquals("whitelist", connection.getAccessModel(NODE));

        useEmptyStore();
        assertEquals(Collections.singletonList(OpenPgpKeyUtil.getFingerprint(key)),
                        manager.restoreSecretKeyServerBackup(() -> passphrase));
        assertArrayEquals(key.getEncoded(), store.getSecretKeysOf(ownJid).getEncoded());
    }

    @Test
    public void nodeIsConfiguredIfItCanNotBeCreatedWithConfigurationTest() throws SmackException, IOException,
                    XMPPException, InterruptedException, PGPException, NoSuchAlgorithmException,
                    NoSuchProviderException, InvalidAlgorithmParameterException, MissingUserIdOnKeyException,
                    MissingOpenPgpKeyException {
        connection.refuseCreateWithConfiguration = true;
        importKey();
        manager.backupSecretKeyToServer(availableKeys -> availableKeys);

        List<String> requests = connection.takeRequests();
        assertTrue(requests.indexOf("configure " + NODE) < requests.indexOf("publish " + NODE), requests.toString());
        assertTrue(requests.contains("configure " + NODE), requests.toString());
        assertEquals("whitelist", connection.getAccessModel(NODE));
    }

    @Test
    public void nodeDeletedByOtherClientIsCreatedAgainTest() throws SmackException, IOException, XMPPException,
                    InterruptedException, PGPException, NoSuchAlgorithmException, NoSuchProviderException,
                    InvalidAlgorithmParameterException, MissingUserIdOnKeyException, MissingOpenPgpKeyException {
        importKey();
        manager.backupSecretKeyToServer(availableKeys -> availableKeys);
        connection.takeRequests();
        manager.backupSecretKeyToServer(availableKeys -> availableKeys);
        assertEquals(Arrays.asList("configuration " + NODE, "publish " + NODE), connection.takeRequests());

        connection.nodes.remove(NODE);
        manager.backupSecretKeyToServer(availableKeys -> availableKeys);
        assertEquals(Arrays.asList("configuration " + NODE, "info " + NODE, "create " + NODE, "configuration " + NODE,
                        "publish " + NODE), connection.takeRequests());
        assertEquals("whitelist", connection.getAccessModel(NODE));
    }

    @Test
    public void restoringDoesNotCreateNodeTest() {
        assertNoBackup();
        assertFalse(connection.nodes.containsKey(NODE));

        connection.nodes.put(NODE, "");
        assertNoBackup();

        // The node was deleted by another client in the meantime.
        connection.nodes.remove(NODE);
        assertNoBackup();
        assertFalse(connection.nodes.containsKey(NODE));
    }

    private void assertNoBackup() {
        assertThrows(NoBackupFoundException.class, () -> manager.restoreSecretKeyServerBackup(() -> {
            throw new AssertionError();
        }));
    }

    @Test
    public void itemWithoutSecretKeyTest() {
        connection.nodes.put(NODE, "<item id='1'/>");
        assertNoBackup();
        connection.nodes.put(NODE, "<item id='1'><unknown xmlns='https://example.org'/></item>");
        assertNoBackup();
        connection.nodes.put(NODE, "<item id='1'><pubkey xmlns='urn:xmpp:openpgp:0'><data>AAAA</data></pubkey></item>");
        assertNoBackup();
    }

    @Test
    public void otherErrorsAreReportedTest() {
        connection.nodes.put(NODE, "");
        connection.errors.put(NODE, "forbidden");
        XMPPException.XMPPErrorException exception = assertThrows(XMPPException.XMPPErrorException.class,
                        () -> manager.restoreSecretKeyServerBackup(() -> null));
        assertEquals(StanzaError.Condition.forbidden, exception.getStanzaError().getCondition());
    }

    @Test
    public void allKeysAreRestoredTest() throws SmackException, IOException, XMPPException, InterruptedException,
                    PGPException, NoSuchAlgorithmException, NoSuchProviderException, InvalidAlgorithmParameterException,
                    MissingUserIdOnKeyException, MissingOpenPgpKeyException, InvalidBackupCodeException,
                    NoBackupFoundException {
        PGPSecretKeyRing[] keys = { importKey(), importKey(), importKey() };
        OpenPgpSecretKeyBackupPassphrase passphrase = manager.backupSecretKeyToServer(availableKeys -> availableKeys);

        useEmptyStore();
        List<OpenPgpV4Fingerprint> restoredKeys = manager.restoreSecretKeyServerBackup(() -> passphrase);
        assertEquals(3, restoredKeys.size());
        assertEquals(3, store.getSecretKeysOf(ownJid).size());
        assertEquals(3, store.getPublicKeysOf(ownJid).size());
        for (PGPSecretKeyRing key : keys) {
            OpenPgpV4Fingerprint fingerprint = OpenPgpKeyUtil.getFingerprint(key);
            assertArrayEquals(key.getEncoded(), store.getSecretKeyRing(ownJid, fingerprint).getEncoded());
            assertArrayEquals(key.toCertificate().getEncoded(), store.getPublicKeyRing(ownJid, fingerprint).getEncoded());
            assertTrue(manager.getOpenPgpSelf().isTrusted(fingerprint));
            assertTrue(restoredKeys.contains(fingerprint));
        }
    }

    /**
     * If the file with the secret keys is empty, then no new key must be generated, but the backup can be restored.
     *
     * @throws SmackException if an unexpected error occurs.
     * @throws IOException if an unexpected I/O error occurs.
     * @throws XMPPException if an unexpected error occurs.
     * @throws InterruptedException if the thread was interrupted.
     * @throws PGPException if the key could not be created or read.
     * @throws NoSuchAlgorithmException if the key could not be created.
     * @throws NoSuchProviderException if the key could not be created.
     * @throws InvalidAlgorithmParameterException if the key could not be created.
     * @throws MissingUserIdOnKeyException if the key has no User ID.
     * @throws MissingOpenPgpKeyException if the key is missing.
     * @throws InvalidBackupCodeException if the backup code is wrong.
     * @throws NoBackupFoundException if there is no backup.
     */
    @Test
    public void backupReplacesEmptyFileTest() throws SmackException, IOException, XMPPException, InterruptedException,
                    PGPException, NoSuchAlgorithmException, NoSuchProviderException, InvalidAlgorithmParameterException,
                    MissingUserIdOnKeyException, MissingOpenPgpKeyException, InvalidBackupCodeException,
                    NoBackupFoundException {
        PGPSecretKeyRing key = importKey();
        OpenPgpSecretKeyBackupPassphrase passphrase = manager.backupSecretKeyToServer(availableKeys -> availableKeys);

        useEmptyStore();
        importKey();
        try (Stream<Path> files = Files.walk(directory.resolve("new"))) {
            Path file = files.filter(path -> path.endsWith("secring.skr")).findFirst().get();
            Files.write(file, new byte[0]);
        }
        useEmptyStore();

        assertThrows(IOException.class, () -> manager.announceSupportAndPublish());
        assertThrows(IOException.class, () -> store.getSecretKeysOf(ownJid));

        assertEquals(Collections.singletonList(OpenPgpKeyUtil.getFingerprint(key)),
                        manager.restoreSecretKeyServerBackup(() -> passphrase));
        assertArrayEquals(key.getEncoded(), store.getSecretKeysOf(ownJid).getEncoded());
    }

    @Test
    public void nothingToBackUpTest() throws SmackException, IOException, XMPPException, InterruptedException,
                    PGPException, NoSuchAlgorithmException, NoSuchProviderException, InvalidAlgorithmParameterException,
                    MissingUserIdOnKeyException, MissingOpenPgpKeyException {
        MissingOpenPgpKeyException exception = assertThrows(MissingOpenPgpKeyException.class,
                        () -> manager.backupSecretKeyToServer(availableKeys -> availableKeys));
        assertEquals(ownJid, exception.getOwner());
        assertNull(exception.getFingerprint());

        importKey();
        manager.backupSecretKeyToServer(availableKeys -> availableKeys);
        String backup = connection.nodes.get(NODE);
        assertThrows(MissingOpenPgpKeyException.class,
                        () -> manager.backupSecretKeyToServer(availableKeys -> Collections.emptySet()));
        assertEquals(backup, connection.nodes.get(NODE));
    }

    @Test
    public void unusableKeyInBackupIsSkippedTest() throws SmackException, IOException, XMPPException,
                    InterruptedException, PGPException, NoSuchAlgorithmException, NoSuchProviderException,
                    InvalidAlgorithmParameterException, InvalidBackupCodeException, MissingUserIdOnKeyException,
                    NoBackupFoundException {
        byte[] key = store.generateKeyRing(ownJid).getEncoded();
        byte[] keyOfOtherUser = store.generateKeyRing(JidTestUtil.BARE_JID_1).getEncoded();
        OpenPgpSecretKeyBackupPassphrase passphrase = SecretKeyBackupHelper.generateBackupPassword();

        for (byte[] keys : new byte[][] { concatenate(key, keyOfOtherUser), concatenate(keyOfOtherUser, key) }) {
            setBackup(keys, passphrase);
            useEmptyStore();
            assertEquals(1, manager.restoreSecretKeyServerBackup(() -> passphrase).size());
            assertArrayEquals(key, store.getSecretKeysOf(ownJid).getEncoded());
            store.deleteSecretKeyRing(ownJid, manager.getOurFingerprint());
        }

        setBackup(keyOfOtherUser, passphrase);
        assertThrows(MissingUserIdOnKeyException.class, () -> manager.restoreSecretKeyServerBackup(() -> passphrase));

        setBackup(new byte[0], passphrase);
        assertThrows(IOException.class, () -> manager.restoreSecretKeyServerBackup(() -> passphrase));
        assertNull(store.getSecretKeysOf(ownJid));
    }

    private void setBackup(byte[] keys, OpenPgpSecretKeyBackupPassphrase passphrase) throws PGPException, IOException {
        connection.nodes.put(NODE, "<item id='1'>" + SecretKeyBackupHelper.createSecretkeyElement(keys, passphrase).toXML()
                        + "</item>");
    }

    private PGPSecretKeyRing importKey() throws PGPException, NoSuchAlgorithmException, NoSuchProviderException,
                    InvalidAlgorithmParameterException, IOException, MissingUserIdOnKeyException {
        PGPSecretKeyRing key = store.generateKeyRing(ownJid);
        store.importSecretKey(ownJid, key);
        return key;
    }

    private void useEmptyStore() {
        store = new FileBasedOpenPgpStore(directory.resolve("new").toFile());
        manager.setOpenPgpProvider(new PainlessOpenPgpProvider(store));
    }
}
