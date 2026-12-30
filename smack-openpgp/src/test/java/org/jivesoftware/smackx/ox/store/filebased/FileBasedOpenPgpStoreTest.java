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
package org.jivesoftware.smackx.ox.store.filebased;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.InvalidAlgorithmParameterException;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.jivesoftware.smackx.ox.exception.MissingUserIdOnKeyException;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpTrustStore.Trust;

import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPPublicKeyRingCollection;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.bouncycastle.openpgp.PGPSecretKeyRingCollection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.JidTestUtil;
import org.pgpainless.key.OpenPgpV4Fingerprint;

@SuppressWarnings("JavaUtilDate")
public class FileBasedOpenPgpStoreTest extends SmackTestSuite {

    private static final BareJid ALICE = JidTestUtil.BARE_JID_1;

    private static final OpenPgpV4Fingerprint FINGERPRINT = new OpenPgpV4Fingerprint("DEADBEEFDEADBEEFDEADBEEFDEADBEEFDEADBEEF");

    @TempDir
    private Path directory;

    /**
     * Otherwise the change is lost after a restart, and trying it again has no effect.
     *
     * @throws PGPException if the key could not be created.
     * @throws NoSuchAlgorithmException if the key could not be created.
     * @throws InvalidAlgorithmParameterException if the key could not be created.
     * @throws IOException if an unexpected I/O error occurs.
     * @throws MissingUserIdOnKeyException if the key has no User ID.
     */
    @Test
    public void failedWriteDoesNotChangeTheCachedKeysTest() throws PGPException, NoSuchAlgorithmException,
                    InvalidAlgorithmParameterException, IOException, MissingUserIdOnKeyException {
        FailingKeyStore store = new FailingKeyStore(directory.toFile());
        PGPSecretKeyRing key = store.generateKeyRing(ALICE);
        OpenPgpV4Fingerprint fingerprint = new OpenPgpV4Fingerprint(key);
        Map<OpenPgpV4Fingerprint, Date> dates = Collections.singletonMap(fingerprint, new Date(0));

        assertThrows(IOException.class, () -> store.importPublicKey(ALICE, key.toCertificate()));
        assertThrows(IOException.class, () -> store.importSecretKey(ALICE, key));
        assertThrows(IOException.class, () -> store.setPublicKeyFetchDates(ALICE, dates));
        assertNull(store.getPublicKeysOf(ALICE));
        assertNull(store.getSecretKeysOf(ALICE));
        assertTrue(store.getPublicKeyFetchDates(ALICE).isEmpty());

        store.isFailing = false;
        store.importPublicKey(ALICE, key.toCertificate());
        store.importSecretKey(ALICE, key);
        store.setPublicKeyFetchDates(ALICE, dates);

        store.isFailing = true;
        assertThrows(IOException.class, () -> store.deletePublicKeyRing(ALICE, fingerprint));
        assertThrows(IOException.class, () -> store.deleteSecretKeyRing(ALICE, fingerprint));
        assertThrows(IOException.class, () -> store.setPublicKeyFetchDates(ALICE, null));
        for (FileBasedOpenPgpKeyStore currentStore : Arrays.asList(store, new FileBasedOpenPgpKeyStore(directory.toFile()))) {
            assertEquals(1, currentStore.getPublicKeysOf(ALICE).size());
            assertEquals(1, currentStore.getSecretKeysOf(ALICE).size());
            assertEquals(dates, currentStore.getPublicKeyFetchDates(ALICE));
        }
    }

    @Test
    public void failedWriteDoesNotChangeTheCachedTrustTest() throws IOException {
        boolean[] isFailing = { true };
        FileBasedOpenPgpTrustStore store = new FileBasedOpenPgpTrustStore(directory.toFile()) {
            @Override
            protected void writeTrust(BareJid owner, OpenPgpV4Fingerprint fingerprint, Trust trust) throws IOException {
                if (isFailing[0]) {
                    throw new IOException("No space left on device");
                }
                super.writeTrust(owner, fingerprint, trust);
            }
        };
        assertThrows(IOException.class, () -> store.setTrust(ALICE, FINGERPRINT, Trust.untrusted));
        assertEquals(Trust.undecided, store.getTrust(ALICE, FINGERPRINT));
        assertThrows(IOException.class, () -> store.setTrust(ALICE, FINGERPRINT, Trust.untrusted));

        isFailing[0] = false;
        store.setTrust(ALICE, FINGERPRINT, Trust.untrusted);
        assertEquals(Trust.untrusted, store.getTrust(ALICE, FINGERPRINT));
        assertEquals(Trust.untrusted, new FileBasedOpenPgpTrustStore(directory.toFile()).getTrust(ALICE, FINGERPRINT));
    }

    @Test
    public void failedWriteDoesNotChangeTheCachedMetadataTest() throws IOException {
        FileBasedOpenPgpMetadataStore store = new FileBasedOpenPgpMetadataStore(directory.toFile()) {
            @Override
            public void writeAnnouncedFingerprintsOf(BareJid contact, Map<OpenPgpV4Fingerprint, Date> metadata)
                            throws IOException {
                throw new IOException("No space left on device");
            }
        };
        assertThrows(IOException.class, () -> store.setAnnouncedFingerprintsOf(ALICE,
                        Collections.singletonMap(FINGERPRINT, new Date(0))));
        assertTrue(store.getAnnouncedFingerprintsOf(ALICE).isEmpty());
    }

    @Test
    public void trustCanBeResetTest() throws IOException {
        File file = new File(FileBasedOpenPgpStore.getContactsPath(directory.toFile(), ALICE),
                        FileBasedOpenPgpTrustStore.TRUST_RECORD(FINGERPRINT));
        for (Trust undecided : new Trust[] { null, Trust.undecided }) {
            // The second store does not know the present trust when it is changed.
            FileBasedOpenPgpTrustStore store = new FileBasedOpenPgpTrustStore(directory.toFile());
            for (FileBasedOpenPgpTrustStore currentStore : Arrays.asList(store, new FileBasedOpenPgpTrustStore(directory.toFile()))) {
                store.setTrust(ALICE, FINGERPRINT, Trust.undecided);
                store.setTrust(ALICE, FINGERPRINT, Trust.trusted);
                assertTrue(file.exists());

                currentStore.setTrust(ALICE, FINGERPRINT, undecided);
                assertEquals(Trust.undecided, currentStore.getTrust(ALICE, FINGERPRINT));
                assertFalse(file.exists());
            }
        }
    }

    @Test
    public void deletingKeysOfUnknownOwnerHasNoEffectTest() throws IOException, PGPException {
        FileBasedOpenPgpKeyStore store = new FileBasedOpenPgpKeyStore(directory.toFile());
        store.deletePublicKeyRing(ALICE, FINGERPRINT);
        store.deleteSecretKeyRing(ALICE, FINGERPRINT);
        assertNull(store.getPublicKeysOf(ALICE));
        assertNull(store.getSecretKeysOf(ALICE));
    }

    @Test
    public void damagedFilesAreClosedTest() throws IOException, PGPException, NoSuchAlgorithmException,
                    InvalidAlgorithmParameterException, MissingUserIdOnKeyException {
        FileBasedOpenPgpKeyStore store = new FileBasedOpenPgpKeyStore(directory.toFile());
        PGPSecretKeyRing key = store.generateKeyRing(ALICE);
        store.importPublicKey(ALICE, key.toCertificate());
        store.importSecretKey(ALICE, key);

        Path contactDirectory = FileBasedOpenPgpStore.getContactsPath(directory.toFile(), ALICE).toPath();
        for (String name : new String[] { "pubring.pkr", "secring.skr" }) {
            Path file = contactDirectory.resolve(name);
            byte[] content = Files.readAllBytes(file);
            Files.write(file, Arrays.copyOf(content, content.length / 2));
        }

        FileBasedOpenPgpKeyStore newStore = new FileBasedOpenPgpKeyStore(directory.toFile());
        assertThrows(IOException.class, () -> newStore.getPublicKeysOf(ALICE));
        assertThrows(IOException.class, () -> newStore.getSecretKeysOf(ALICE));

        Path openFiles = Paths.get("/proc/self/fd");
        assumeTrue(Files.isDirectory(openFiles));
        assertEquals(Collections.emptyList(), getTargetsBelow(openFiles, contactDirectory.toRealPath()));
    }

    private static List<Path> getTargetsBelow(Path openFiles, Path directory) throws IOException {
        try (Stream<Path> links = Files.list(openFiles)) {
            return links.map(FileBasedOpenPgpStoreTest::readLink)
                            .filter(target -> target != null && target.startsWith(directory))
                            .collect(Collectors.toList());
        }
    }

    private static Path readLink(Path link) {
        try {
            return Files.readSymbolicLink(link);
        } catch (IOException e) {
            // The file was closed in the meantime.
            return null;
        }
    }

    private static final class FailingKeyStore extends FileBasedOpenPgpKeyStore {

        private boolean isFailing = true;

        private FailingKeyStore(File basePath) {
            super(basePath);
        }

        private void maybeFail() throws IOException {
            if (isFailing) {
                throw new IOException("No space left on device");
            }
        }

        @Override
        public void writePublicKeysOf(BareJid owner, PGPPublicKeyRingCollection publicKeys) throws IOException {
            maybeFail();
            super.writePublicKeysOf(owner, publicKeys);
        }

        @Override
        public void writeSecretKeysOf(BareJid owner, PGPSecretKeyRingCollection secretKeys) throws IOException {
            maybeFail();
            super.writeSecretKeysOf(owner, secretKeys);
        }

        @Override
        protected void writeKeyFetchDates(BareJid owner, Map<OpenPgpV4Fingerprint, Date> dates) throws IOException {
            maybeFail();
            super.writeKeyFetchDates(owner, dates);
        }
    }
}
