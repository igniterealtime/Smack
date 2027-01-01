/*
 *
 * Copyright 2018 Paul Schaub.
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

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Date;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;

import org.jivesoftware.smack.internal.AtomicFileWriter;
import org.jivesoftware.smack.util.FileUtils;
import org.jivesoftware.smack.util.Objects;

import org.jivesoftware.smackx.ox.OpenPgpV4Fingerprint;
import org.jivesoftware.smackx.ox.store.abstr.AbstractOpenPgpKeyStore;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpKeyStore;

import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPPublicKeyRingCollection;
import org.bouncycastle.openpgp.PGPSecretKeyRingCollection;
import org.bouncycastle.openpgp.PGPUtil;
import org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator;
import org.jxmpp.jid.BareJid;

/**
 * This class is an implementation of the {@link OpenPgpKeyStore}, which stores keys in a file structure.
 * The keys are stored in the following directory structure:
 *
 * <pre>
 * {@code
 * <basePath>/
 *     <userjid@server.tld>/
 *         pubring.pkr      // public keys of the user/contact
 *         secring.skr      // secret keys of the user
 *         keyFetchDates.list  // announced dates of the fetched versions of the users keys
 * }
 * </pre>
 */
public class FileBasedOpenPgpKeyStore extends AbstractOpenPgpKeyStore {

    private static final String PUB_RING = "pubring.pkr";
    private static final String SEC_RING = "secring.skr";

    /**
     * Smack 4.5.0 and older stored the dates in "fetchDates.list". But they ignored new versions of known keys, for example
     * a revocation, after they had been fetched. As the dates are not taken over from the old file, all keys are fetched
     * once again. Smack 4.5.1 stored the local time of the request in the present file. Those dates do not match the announced
     * ones, which has the same effect.
     */
    private static final String FETCH_DATES = "keyFetchDates.list";

    private static final Set<PosixFilePermission> OWNER_PERMISSIONS = EnumSet.of(PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE);

    private final File basePath;

    public FileBasedOpenPgpKeyStore(File basePath) {
        this.basePath = Objects.requireNonNull(basePath);
    }

    @Override
    public void writePublicKeysOf(BareJid owner, PGPPublicKeyRingCollection publicKeys) throws IOException {
        File file = getPublicKeyRingPath(owner);

        if (publicKeys == null) {
            FileUtils.maybeDeleteFileOrThrow(file);
            return;
        }

        AtomicFileWriter.writeAtomically(file, publicKeys::encode);
    }

    @Override
    public void writeSecretKeysOf(BareJid owner, PGPSecretKeyRingCollection secretKeys) throws IOException {
        File file = getSecretKeyRingPath(owner);

        if (secretKeys == null) {
            FileUtils.maybeDeleteFileOrThrow(file);
            return;
        }

        AtomicFileWriter.writeAtomically(file, secretKeys::encode);
    }

    @Override
    public PGPPublicKeyRingCollection readPublicKeysOf(BareJid owner)
            throws IOException, PGPException {
        File file = getPublicKeyRingPath(owner);
        if (!file.exists()) {
            return null;
        }

        try (FileInputStream inputStream = FileUtils.prepareFileInputStream(file)) {
            return new PGPPublicKeyRingCollection(PGPUtil.getDecoderStream(inputStream), new BcKeyFingerprintCalculator());
        }
    }

    @Override
    public PGPSecretKeyRingCollection readSecretKeysOf(BareJid owner) throws IOException, PGPException {
        File file = getSecretKeyRingPath(owner);
        if (!file.exists()) {
            return null;
        }

        denyAccessOfOthers(file.toPath());

        PGPSecretKeyRingCollection secretKeys;
        try (FileInputStream inputStream = FileUtils.prepareFileInputStream(file)) {
            secretKeys = new PGPSecretKeyRingCollection(PGPUtil.getDecoderStream(inputStream),
                            new BcKeyFingerprintCalculator());
        }
        if (!secretKeys.iterator().hasNext()) {
            // Do not treat this as if there were no keys, as then a new key would be generated and published.
            String message = "There is no secret key in " + file.getAbsolutePath();
            // Only an empty file can be replaced without losing something.
            throw file.length() == 0 ? new LostSecretKeysException(message) : new IOException(message);
        }
        return secretKeys;
    }

    /**
     * Older versions of Smack created the file with the default permissions, so that others may be able to read it.
     *
     * @param file the file with the secret keys.
     */
    private static void denyAccessOfOthers(Path file) {
        PosixFileAttributeView view = Files.getFileAttributeView(file, PosixFileAttributeView.class);
        if (view == null) {
            return;
        }

        try {
            Set<PosixFilePermission> permissions = view.readAttributes().permissions();
            if (permissions.retainAll(OWNER_PERMISSIONS)) {
                view.setPermissions(permissions);
            }
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            LOGGER.log(Level.FINE, "Could not restrict the permissions of " + file, e);
        }
    }

    @Override
    protected Map<OpenPgpV4Fingerprint, Date> readKeyFetchDates(BareJid owner) throws IOException {
        return FileBasedOpenPgpMetadataStore.readFingerprintsAndDates(getFetchDatesPath(owner));
    }

    @Override
    protected void writeKeyFetchDates(BareJid owner, Map<OpenPgpV4Fingerprint, Date> dates) throws IOException {
        FileBasedOpenPgpMetadataStore.writeFingerprintsAndDates(dates, getFetchDatesPath(owner));
    }

    private File getPublicKeyRingPath(BareJid jid) {
        return new File(FileBasedOpenPgpStore.getContactsPath(basePath, jid), PUB_RING);
    }

    private File getSecretKeyRingPath(BareJid jid) {
        return new File(FileBasedOpenPgpStore.getContactsPath(basePath, jid), SEC_RING);
    }

    private File getFetchDatesPath(BareJid jid) {
        return new File(FileBasedOpenPgpStore.getContactsPath(basePath, jid), FETCH_DATES);
    }
}
