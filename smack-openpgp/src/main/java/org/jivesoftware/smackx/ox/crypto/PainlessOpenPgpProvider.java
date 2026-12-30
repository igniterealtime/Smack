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
package org.jivesoftware.smackx.ox.crypto;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.jivesoftware.smack.SmackException.NoResponseException;
import org.jivesoftware.smack.SmackException.NotConnectedException;
import org.jivesoftware.smack.XMPPConnection;
import org.jivesoftware.smack.XMPPException.XMPPErrorException;
import org.jivesoftware.smack.util.Objects;
import org.jivesoftware.smack.util.stringencoder.Base64;

import org.jivesoftware.smackx.ox.OpenPgpContact;
import org.jivesoftware.smackx.ox.OpenPgpMessage;
import org.jivesoftware.smackx.ox.OpenPgpSelf;
import org.jivesoftware.smackx.ox.element.CryptElement;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.element.SignElement;
import org.jivesoftware.smackx.ox.element.SigncryptElement;
import org.jivesoftware.smackx.ox.internal.OpenPgpKeyUtil;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;
import org.jivesoftware.smackx.pubsub.PubSubException.NotALeafNodeException;
import org.jivesoftware.smackx.pubsub.PubSubException.NotAPubSubNodeException;

import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPPublicKeyRing;
import org.bouncycastle.openpgp.PGPPublicKeyRingCollection;
import org.bouncycastle.openpgp.PGPSecretKey;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.bouncycastle.openpgp.PGPSecretKeyRingCollection;
import org.bouncycastle.openpgp.PGPSignature;
import org.bouncycastle.util.io.Streams;
import org.pgpainless.PGPainless;
import org.pgpainless.algorithm.CompressionAlgorithm;
import org.pgpainless.algorithm.DocumentSignatureType;
import org.pgpainless.algorithm.EncryptionPurpose;
import org.pgpainless.algorithm.KeyFlag;
import org.pgpainless.decryption_verification.ConsumerOptions;
import org.pgpainless.decryption_verification.DecryptionStream;
import org.pgpainless.decryption_verification.MessageMetadata;
import org.pgpainless.decryption_verification.MissingPublicKeyCallback;
import org.pgpainless.decryption_verification.OpenPgpMetadata;
import org.pgpainless.decryption_verification.SignatureVerification;
import org.pgpainless.encryption_signing.EncryptionOptions;
import org.pgpainless.encryption_signing.EncryptionStream;
import org.pgpainless.encryption_signing.ProducerOptions;
import org.pgpainless.encryption_signing.SigningOptions;
import org.pgpainless.exception.SignatureValidationException;
import org.pgpainless.key.OpenPgpV4Fingerprint;
import org.pgpainless.key.info.KeyRingInfo;
import org.pgpainless.signature.consumer.SignaturePicker;
import org.pgpainless.signature.subpackets.SignatureSubpacketsUtil;

public class PainlessOpenPgpProvider implements OpenPgpProvider {

    private static final Logger LOGGER = Logger.getLogger(PainlessOpenPgpProvider.class.getName());

    /**
     * The maximum size of a decrypted message in bytes. The size of the encrypted message is limited by the servers.
     */
    private static final int MAX_DECRYPTED_SIZE = 2 * 1024 * 1024;

    /**
     * The maximum number of signatures of a message. A message is usually signed with a single key.
     */
    private static final int MAX_SIGNATURES = 64;

    private final OpenPgpStore store;

    public PainlessOpenPgpProvider(OpenPgpStore store) {
        this.store = Objects.requireNonNull(store);
    }

    @Override
    public OpenPgpStore getStore() {
        return store;
    }

    @Override
    public OpenPgpElementAndMetadata signAndEncrypt(SigncryptElement element, OpenPgpSelf self, Collection<OpenPgpContact> recipients)
            throws IOException, PGPException {
        try {
            return signAndEncryptInternal(element, self, recipients);
        } catch (RuntimeException e) {
            // PGPainless and Bouncy Castle use unchecked exceptions to report malformed or unsupported keys.
            throw new PGPException("Could not create OpenPGP message", e);
        }
    }

    private OpenPgpElementAndMetadata signAndEncryptInternal(SigncryptElement element, OpenPgpSelf self, Collection<OpenPgpContact> recipients)
            throws IOException, PGPException {
        InputStream plainText = element.toInputStream();
        ByteArrayOutputStream cipherText = new ByteArrayOutputStream();

        // Do this first, so that a missing own key is reported as such.
        SigningOptions signOpts = createSigningOptions(self);

        EncryptionOptions encOpts = EncryptionOptions.encryptCommunications();
        for (OpenPgpContact contact : recipients) {
            addRecipient(encOpts, contact);
        }
        addRecipient(encOpts, self);

        EncryptionStream cipherStream = PGPainless.encryptAndOrSign()
                .onOutputStream(cipherText)
                .withOptions(ProducerOptions
                        .signAndEncrypt(encOpts, signOpts)
                        .setAsciiArmor(false)
                        .overrideCompressionAlgorithm(CompressionAlgorithm.UNCOMPRESSED));

        Streams.pipeAll(plainText, cipherStream);
        plainText.close();
        cipherStream.flush();
        cipherStream.close();
        cipherText.close();

        String base64 = Base64.encodeToString(cipherText.toByteArray());
        OpenPgpElement openPgpElement = new OpenPgpElement(base64);

        return new OpenPgpElementAndMetadata(openPgpElement, cipherStream.getResult());
    }

    @Override
    public OpenPgpElementAndMetadata sign(SignElement element, OpenPgpSelf self)
            throws IOException, PGPException {
        try {
            return signInternal(element, self);
        } catch (RuntimeException e) {
            // PGPainless and Bouncy Castle use unchecked exceptions to report malformed or unsupported keys.
            throw new PGPException("Could not create OpenPGP message", e);
        }
    }

    private OpenPgpElementAndMetadata signInternal(SignElement element, OpenPgpSelf self)
            throws IOException, PGPException {
        InputStream plainText = element.toInputStream();
        ByteArrayOutputStream cipherText = new ByteArrayOutputStream();

        EncryptionStream cipherStream = PGPainless.encryptAndOrSign()
                .onOutputStream(cipherText)
                .withOptions(ProducerOptions
                        .sign(createSigningOptions(self))
                        .setAsciiArmor(false)
                        .overrideCompressionAlgorithm(CompressionAlgorithm.UNCOMPRESSED));

        Streams.pipeAll(plainText, cipherStream);
        plainText.close();
        cipherStream.flush();
        cipherStream.close();
        cipherText.close();

        String base64 = Base64.encodeToString(cipherText.toByteArray());
        OpenPgpElement openPgpElement = new OpenPgpElement(base64);

        return new OpenPgpElementAndMetadata(openPgpElement, cipherStream.getResult());
    }

    @Override
    public OpenPgpElementAndMetadata encrypt(CryptElement element, OpenPgpSelf self, Collection<OpenPgpContact> recipients)
            throws IOException, PGPException {
        try {
            return encryptInternal(element, self, recipients);
        } catch (RuntimeException e) {
            // PGPainless and Bouncy Castle use unchecked exceptions to report malformed or unsupported keys.
            throw new PGPException("Could not create OpenPGP message", e);
        }
    }

    private static OpenPgpElementAndMetadata encryptInternal(CryptElement element, OpenPgpSelf self, Collection<OpenPgpContact> recipients)
            throws IOException, PGPException {
        InputStream plainText = element.toInputStream();
        ByteArrayOutputStream cipherText = new ByteArrayOutputStream();

        EncryptionOptions encOpts = EncryptionOptions.encryptCommunications();
        for (OpenPgpContact contact : recipients) {
            addRecipient(encOpts, contact);
        }
        addRecipient(encOpts, self);

        EncryptionStream cipherStream = PGPainless.encryptAndOrSign()
                .onOutputStream(cipherText)
                .withOptions(ProducerOptions
                        .encrypt(encOpts)
                        .setAsciiArmor(false)
                        .overrideCompressionAlgorithm(CompressionAlgorithm.UNCOMPRESSED)
                );

        Streams.pipeAll(plainText, cipherStream);
        plainText.close();
        cipherStream.flush();
        cipherStream.close();
        cipherText.close();

        String base64 = Base64.encodeToString(cipherText.toByteArray());
        OpenPgpElement openPgpElement = new OpenPgpElement(base64);

        return new OpenPgpElementAndMetadata(openPgpElement, cipherStream.getResult());
    }

    @Override
    public OpenPgpMessage decryptAndOrVerify(XMPPConnection connection, OpenPgpElement element, final OpenPgpSelf self, final OpenPgpContact sender) throws IOException, PGPException {
        try {
            return decryptAndOrVerifyInternal(connection, element, self, sender);
        } catch (RuntimeException e) {
            // PGPainless and Bouncy Castle use unchecked exceptions to report malformed or unsupported messages and keys.
            throw new PGPException("Could not process OpenPGP message", e);
        }
    }

    @SuppressWarnings("JavaUtilDate")
    private OpenPgpMessage decryptAndOrVerifyInternal(XMPPConnection connection, OpenPgpElement element, final OpenPgpSelf self, final OpenPgpContact sender) throws IOException, PGPException {
        ByteArrayOutputStream plainText = new ByteArrayOutputStream();
        InputStream cipherText = element.toInputStream();
        throwIfNotBinary(cipherText);

        PGPPublicKeyRingCollection announcedPublicKeys = sender.getAnnouncedPublicKeys();
        final boolean areKeysUpToDate = announcedPublicKeys == null;
        if (announcedPublicKeys == null) {
            try {
                sender.updateKeys(connection);
            } catch (NotALeafNodeException | NotAPubSubNodeException | XMPPErrorException | IOException e) {
                // The sender has no keys, or announces invalid ones. This does not matter if the message is not signed.
                LOGGER.log(Level.FINE, "Could not fetch the keys of " + sender.getJid(), e);
            } catch (NotConnectedException | NoResponseException e) {
                if (sender.getAnyPublicKeys() == null) {
                    throw new PGPException("Abort decryption due to lack of keys", e);
                }
                LOGGER.log(Level.FINE, "Could not fetch the keys of " + sender.getJid(), e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new PGPException("Abort decryption due to lack of keys", e);
            }
            announcedPublicKeys = sender.getAnnouncedPublicKeys();
        }

        final PGPPublicKeyRingCollection announcedKeys = announcedPublicKeys;
        // The sender chooses the number of signatures. As the announced keys are not added to the ConsumerOptions, this
        // callback is invoked for every one of them.
        MissingPublicKeyCallback publicKeyCallback = new MissingPublicKeyCallback() {

            private int signatures;

            // Only try to fetch the keys once, and also only read them once from the store.
            private boolean updateKeys = !areKeysUpToDate;
            private PGPPublicKeyRingCollection anyKeys;

            @Override
            public PGPPublicKeyRing onMissingPublicKeyEncountered(Long keyId) {
                signatures++;
                if (signatures > MAX_SIGNATURES) {
                    throw new IllegalArgumentException("The message has more than " + MAX_SIGNATURES + " signatures");
                }

                PGPPublicKeyRing ring = find(announcedKeys, keyId);
                if (ring != null) {
                    return ring;
                }

                if (updateKeys) {
                    updateKeys = false;
                    try {
                        sender.updateKeys(connection);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        LOGGER.log(Level.FINE, "Interrupted while fetching the keys of " + sender.getJid(), e);
                    } catch (NotALeafNodeException | NotAPubSubNodeException | NotConnectedException | NoResponseException
                            | XMPPErrorException | IOException e) {
                        LOGGER.log(Level.FINE, "Could not fetch the keys of " + sender.getJid(), e);
                    }
                }

                // Also use the keys in the store if they could not be updated, no matter which signature is the first one.
                try {
                    if (anyKeys == null) {
                        anyKeys = sender.getAnyPublicKeys();
                    }
                    PGPPublicKeyRing unannouncedRing = find(anyKeys, keyId);
                    // For example, the User ID could have been revoked. Then the key is no longer one of the sender.
                    return unannouncedRing != null && OpenPgpKeyUtil.hasUserIdOf(unannouncedRing, sender.getJid())
                            ? unannouncedRing : null;
                } catch (IOException | PGPException e) {
                    LOGGER.log(Level.WARNING, "Cannot read the stored keys of " + sender.getJid(), e);
                    return null;
                }
            }
        };

        final Map<Long, PGPPublicKeyRing> verificationKeys = new HashMap<>();
        MissingPublicKeyCallback rememberingCallback = keyId -> {
            PGPPublicKeyRing ring = publicKeyCallback.onMissingPublicKeyEncountered(keyId);
            verificationKeys.put(keyId, ring);
            return ring;
        };

        ConsumerOptions consumerOptions = new ConsumerOptions()
                .verifyNotAfter(OpenPgpKeyUtil.getLatestAcceptedDate())
                .setMissingCertificateCallback(rememberingCallback);
        // A message that is only signed can be verified without an own key.
        PGPSecretKeyRingCollection secretKeys = self.getSecretKeys();
        if (secretKeys != null) {
            consumerOptions.addDecryptionKeys(secretKeys, getStore().getKeyRingProtector());
        }

        DecryptionStream cipherStream = PGPainless.decryptAndOrVerify()
                .onInputStream(cipherText)
                .withOptions(consumerOptions);

        // A small message can be decompressed to an arbitrary amount of data.
        Streams.pipeAllLimited(cipherStream, MAX_DECRYPTED_SIZE, plainText);

        cipherText.close();
        cipherStream.close();
        plainText.close();

        MessageMetadata metadata = cipherStream.getMetadata();
        throwIfSignedOutsideOfEncryption(metadata);
        OpenPgpMetadata info = rejectInvalidSignatures(metadata.toLegacyMetadata(), verificationKeys);

        OpenPgpMessage.State state;
        if (info.isSigned()) {
            if (info.isEncrypted()) {
                state = OpenPgpMessage.State.signcrypt;
            } else {
                state = OpenPgpMessage.State.sign;
            }
        } else if (info.isEncrypted()) {
            state = OpenPgpMessage.State.crypt;
        } else {
            throw new PGPException("Received message appears to be neither encrypted, nor signed.");
        }

        return new OpenPgpMessage(plainText.toByteArray(), state, info);
    }

    /**
     * PGPainless also processes ASCII armored messages, and messages which use the cleartext signature framework. But
     * XEP-0373 § 3.1 only allows binary messages, whose first byte is the header of a packet.
     *
     * @param message the message.
     * @throws IOException if the message can not be read.
     * @throws PGPException if this is not a binary message.
     */
    private static void throwIfNotBinary(InputStream message) throws IOException, PGPException {
        message.mark(1);
        int firstByte = message.read();
        message.reset();
        if (firstByte < 0x80) {
            throw new PGPException("This is not a binary OpenPGP message");
        }
    }

    /**
     * Everybody who knows the content of an encrypted message is able to put a signature in front of it, but only the
     * author is able to put one inside of the encryption. PGPainless does not distinguish them.
     *
     * @param metadata the metadata of the message.
     * @throws PGPException if there is a signature outside of the encryption, or if the message is encrypted more than once.
     */
    private static void throwIfSignedOutsideOfEncryption(MessageMetadata metadata) throws PGPException {
        Iterator<MessageMetadata.EncryptedData> encryptionLayers = metadata.getEncryptionLayers();
        if (!encryptionLayers.hasNext()) {
            return;
        }

        int signaturesInside = 0;
        MessageMetadata.Packet packet = encryptionLayers.next();
        if (encryptionLayers.hasNext()) {
            // There could be a signature between the two, which everybody who knows the content is able to create, too.
            throw new PGPException("The message is encrypted more than once");
        }

        while (packet instanceof MessageMetadata.Layer) {
            MessageMetadata.Layer layer = (MessageMetadata.Layer) packet;
            signaturesInside += layer.getVerifiedOnePassSignatures().size() + layer.getRejectedOnePassSignatures().size()
                    + layer.getVerifiedPrependedSignatures().size() + layer.getRejectedPrependedSignatures().size();
            packet = layer.getChild();
        }

        // This includes signatures that were not verified. Otherwise the result would tell the sender whether the content
        // was guessed correctly.
        int signatures = metadata.getVerifiedInlineSignatures().size() + metadata.getRejectedInlineSignatures().size();
        if (signatures != signaturesInside) {
            throw new PGPException("The message has a signature outside of the encryption");
        }
    }

    /**
     * PGPainless 1.6 does not check if a signature was made after the key expired, nor in all cases if the signing subkey signed
     * the primary key. Newer versions do so.
     *
     * @param metadata the metadata of the message.
     * @param verificationKeys the keys used to verify the signatures, by the ID of the primary key or subkey.
     * @return metadata in which such signatures are not verified.
     */
    private static OpenPgpMetadata rejectInvalidSignatures(OpenPgpMetadata metadata,
            Map<Long, PGPPublicKeyRing> verificationKeys) {
        List<SignatureVerification> verified = new ArrayList<>();
        List<SignatureVerification.Failure> rejected = new ArrayList<>(metadata.getInvalidInbandSignatures());
        for (SignatureVerification signature : metadata.getVerifiedInbandSignatures()) {
            long keyId = signature.getSigningKey().getSubkeyId();
            PGPPublicKeyRing key = verificationKeys.get(keyId);
            if (!isSigningKeyBound(signature.getSignature(), keyId, key)) {
                rejected.add(new SignatureVerification.Failure(signature,
                        new SignatureValidationException("The subkey is not bound as a signing key")));
            } else if (isMadeAfterExpiration(signature.getSignature(), keyId, key)) {
                rejected.add(new SignatureVerification.Failure(signature,
                        new SignatureValidationException("The signature was made after the key expired")));
            } else {
                verified.add(signature);
            }
        }

        return new OpenPgpMetadata(metadata.getRecipientKeyIds(), metadata.getDecryptionKey(), metadata.getSessionKey(),
                metadata.getCompressionAlgorithm(), verified, rejected, metadata.getVerifiedDetachedSignatures(),
                metadata.getInvalidDetachedSignatures(), metadata.getFileName(), metadata.getModificationDate(),
                metadata.getFileEncoding(), metadata.isCleartextSigned());
    }

    /**
     * Everybody can add the subkey of someone else to the own key. Therefore a signing subkey also has to sign the primary key,
     * see RFC 4880 § 5.2.1. PGPainless only demands this signature if the binding signature allows to sign. But if the
     * binding signature does not tell what the subkey can be used for, then PGPainless uses the key flags of the direct-key
     * signature instead, and accepts the subkey without its signature.
     *
     * @param signature the signature of the message.
     * @param keyId the ID of the primary key or subkey that created the signature.
     * @param key the key.
     * @return <code>true</code> if the signature was created by the primary key, or by a subkey that is bound in both
     *         directions.
     */
    private static boolean isSigningKeyBound(PGPSignature signature, long keyId, PGPPublicKeyRing key) {
        if (keyId == key.getPublicKey().getKeyID()) {
            return true;
        }
        // This also verifies the signature of the subkey, if there is the flag. KeyRingInfo would not do so.
        PGPSignature binding = SignaturePicker.pickCurrentSubkeyBindingSignature(key, key.getPublicKey(keyId),
                PGPainless.getPolicy(), signature.getCreationTime());
        List<KeyFlag> keyFlags = binding != null ? SignatureSubpacketsUtil.parseKeyFlags(binding) : null;
        return keyFlags != null && keyFlags.contains(KeyFlag.SIGN_DATA);
    }

    @SuppressWarnings("JavaUtilDate")
    private static boolean isMadeAfterExpiration(PGPSignature signature, long keyId, PGPPublicKeyRing key) {
        Date creation = signature.getCreationTime();
        Date expiration = OpenPgpKeyUtil.getExpirationDate(key, creation);
        // PGPainless already checked that there is a binding signature.
        Date subkeyExpiration = keyId == key.getPublicKey().getKeyID() ? null
                : new KeyRingInfo(key, creation).getSubkeyExpirationDate(new OpenPgpV4Fingerprint(key.getPublicKey(keyId)));
        return (expiration != null && creation.after(expiration))
                || (subkeyExpiration != null && creation.after(subkeyExpiration));
    }

    private static PGPPublicKeyRing find(PGPPublicKeyRingCollection keys, long keyId) {
        if (keys != null) {
            for (PGPPublicKeyRing ring : keys) {
                if (ring.getPublicKey(keyId) != null) {
                    return ring;
                }
            }
        }
        return null;
    }

    /**
     * Sign the message with all signing keys of our key that can be used. PGPainless would use all signing keys, and fail if
     * the secret part of one of them is not available, for example because it is stored on a smart card.
     *
     * @param self our identity.
     * @return the options to sign the message.
     * @throws IOException IO is dangerous
     * @throws PGPException if there is no usable key.
     */
    private SigningOptions createSigningOptions(OpenPgpSelf self) throws IOException, PGPException {
        PGPSecretKeyRing key = self.getSigningKeyRing();
        // The recipients ignore signatures of a key without our User ID.
        List<PGPSecretKey> signingKeys = key != null && OpenPgpKeyUtil.hasUserIdOf(key, self.getJid())
                ? OpenPgpKeyUtil.getUsableSigningKeys(key) : Collections.<PGPSecretKey>emptyList();
        if (signingKeys.isEmpty()) {
            throw new PGPException("There is no key of " + self.getJid() + " that can be used to sign");
        }

        SigningOptions signingOptions = new SigningOptions();
        for (PGPSecretKey signingKey : signingKeys) {
            signingOptions.addInlineSignature(getStore().getKeyRingProtector(), key, signingKey.getKeyID(),
                    DocumentSignatureType.BINARY_DOCUMENT, null);
        }
        return signingOptions;
    }

    /**
     * Encrypt the message to all trusted keys of the contact, except the ones which can not be used, for example because
     * they are expired or revoked.
     *
     * @param encryptionOptions the options to add the keys to.
     * @param contact the contact.
     * @throws IOException IO is dangerous
     * @throws PGPException if there is no usable key.
     */
    private static void addRecipient(EncryptionOptions encryptionOptions, OpenPgpContact contact)
            throws IOException, PGPException {
        boolean foundUsableKey = false;
        PGPPublicKeyRingCollection keys = contact.getTrustedAnnouncedKeys();
        if (keys != null) {
            for (PGPPublicKeyRing key : keys) {
                boolean isUsable = false;
                RuntimeException exception = null;
                try {
                    // Note that EncryptionOptions.addRecipient() does not throw if the primary key is revoked.
                    isUsable = new KeyRingInfo(key).isUsableForEncryption(EncryptionPurpose.COMMUNICATIONS);
                    if (isUsable) {
                        encryptionOptions.addRecipient(key);
                        foundUsableKey = true;
                    }
                } catch (RuntimeException e) {
                    // PGPainless and Bouncy Castle use unchecked exceptions to report malformed or unsupported keys.
                    isUsable = false;
                    exception = e;
                }
                if (!isUsable) {
                    LOGGER.log(Level.WARNING, "Not encrypting to the key " + new OpenPgpV4Fingerprint(key) + " of "
                            + contact.getJid() + ", as it can not be used to encrypt", exception);
                }
            }
        }
        if (!foundUsableKey) {
            throw new PGPException("There is no trusted key of " + contact.getJid() + " that can be used to encrypt");
        }
    }
}
