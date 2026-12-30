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
package org.jivesoftware.smackx.ox;

import java.io.IOException;
import java.util.Collections;

import org.jivesoftware.smackx.ox.internal.OpenPgpKeyUtil;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;

import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPPublicKeyRing;
import org.bouncycastle.openpgp.PGPPublicKeyRingCollection;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.bouncycastle.openpgp.PGPSecretKeyRingCollection;
import org.jxmpp.jid.BareJid;
import org.pgpainless.key.OpenPgpV4Fingerprint;
import org.pgpainless.key.util.KeyRingUtils;

/**
 * This class acts as our own OpenPGP identity. It can be seen as a special view on the {@link OpenPgpStore}, giving
 * access to our own encryption keys etc.
 */
public class OpenPgpSelf extends OpenPgpContact {

    /**
     * Constructor.
     *
     * @param jid our own {@link BareJid}. This is needed to access our keys in the store.
     * @param store the store.
     */
    OpenPgpSelf(BareJid jid, OpenPgpStore store) {
        super(jid, store);
    }

    /**
     * Return true, if we have a secret key available. It might not be possible to use it to sign, see
     * {@link #getSigningKeyRing()}.
     * @return true if we have secret key, otherwise false.
     * @throws IOException IO is dangerous
     * @throws PGPException PGP is brittle
     */
    public boolean hasSecretKeyAvailable() throws IOException, PGPException {
        return getSigningKeyRing() != null;
    }

    /**
     * Return a {@link PGPSecretKeyRingCollection} which contains all of our {@link PGPSecretKeyRing}s.
     * @return collection of our secret keys
     * @throws IOException IO is dangerous
     * @throws PGPException PGP is brittle
     */
    public PGPSecretKeyRingCollection getSecretKeys() throws IOException, PGPException {
        return store.getSecretKeysOf(jid);
    }

    /**
     * Return the {@link PGPSecretKeyRing} which we will use to sign our messages.
     * This is the newest one that can be used to sign, or the newest one if there is none.
     * @return signing key
     * @throws IOException IO is dangerous
     * @throws PGPException PGP is brittle
     */
    @SuppressWarnings("JavaUtilDate")
    public PGPSecretKeyRing getSigningKeyRing() throws IOException, PGPException {
        PGPSecretKeyRingCollection secretKeyRings = getSecretKeys();
        if (secretKeyRings == null) {
            return null;
        }

        PGPSecretKeyRing signingKeyRing = null;
        boolean isSigningKeyRingUsable = false;
        for (PGPSecretKeyRing ring : secretKeyRings) {
            // For example, the newest key may be revoked.
            boolean isUsable = isUsableForSigning(ring);
            if (signingKeyRing == null || (isUsable && !isSigningKeyRingUsable) || (isUsable == isSigningKeyRingUsable
                    && ring.getPublicKey().getCreationTime().after(signingKeyRing.getPublicKey().getCreationTime()))) {
                signingKeyRing = ring;
                isSigningKeyRingUsable = isUsable;
            }
        }

        return signingKeyRing;
    }

    /**
     * Check if the key returned by {@link #getSigningKeyRing()} can be used to sign.
     *
     * @return <code>true</code> if there is a key that is neither expired nor revoked.
     * @throws IOException IO is dangerous
     * @throws PGPException PGP is brittle
     */
    boolean hasUsableSigningKey() throws IOException, PGPException {
        PGPSecretKeyRing signingKeyRing = getSigningKeyRing();
        return signingKeyRing != null && isUsableForSigning(signingKeyRing);
    }

    private boolean isUsableForSigning(PGPSecretKeyRing ring) {
        try {
            return OpenPgpKeyUtil.hasUserIdOf(ring, jid) && !OpenPgpKeyUtil.getUsableSigningKeys(ring).isEmpty();
        } catch (RuntimeException e) {
            // PGPainless and Bouncy Castle use unchecked exceptions to report malformed or unsupported keys.
            return false;
        }
    }

    /**
     * Return the {@link OpenPgpV4Fingerprint} of our signing key.
     * @return fingerprint of signing key
     * @throws IOException IO is dangerous
     * @throws PGPException PGP is brittle
     */
    public OpenPgpV4Fingerprint getSigningKeyFingerprint() throws IOException, PGPException {
        PGPSecretKeyRing signingKeyRing = getSigningKeyRing();
        return signingKeyRing != null ? new OpenPgpV4Fingerprint(signingKeyRing.getPublicKey()) : null;
    }

    /**
     * Return a {@link PGPPublicKeyRingCollection} containing only the public keys belonging to our signing key ring.
     * TODO: Add support for public keys of other devices of the owner.
     *
     * @return public keys, or <code>null</code> if we have no secret key.
     *
     * @throws IOException IO is dangerous.
     * @throws PGPException PGP is brittle.
     */
    @Override
    public PGPPublicKeyRingCollection getAnnouncedPublicKeys() throws IOException, PGPException {
        PGPSecretKeyRing secretKeys = getSigningKeyRing();
        if (secretKeys == null) {
            return null;
        }

        PGPPublicKeyRingCollection anyPublicKeys = getAnyPublicKeys();
        PGPPublicKeyRing publicKeys = anyPublicKeys != null
                ? anyPublicKeys.getPublicKeyRing(secretKeys.getPublicKey().getKeyID()) : null;
        if (publicKeys == null) {
            // Only the secret key was imported.
            publicKeys = KeyRingUtils.publicKeyRingFrom(secretKeys);
        }
        return new PGPPublicKeyRingCollection(Collections.singleton(publicKeys));
    }
}
