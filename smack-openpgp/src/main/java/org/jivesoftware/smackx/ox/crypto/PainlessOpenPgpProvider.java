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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.jivesoftware.smack.SmackException.NoResponseException;
import org.jivesoftware.smack.SmackException.NotConnectedException;
import org.jivesoftware.smack.XMPPConnection;
import org.jivesoftware.smack.XMPPException.XMPPErrorException;
import org.jivesoftware.smack.util.Objects;
import org.jivesoftware.smack.util.stringencoder.Base64;

import org.jivesoftware.smackx.ox.OpenPgpContact;
import org.jivesoftware.smackx.ox.OpenPgpDecryptionRequest;
import org.jivesoftware.smackx.ox.OpenPgpEncryptionRequest;
import org.jivesoftware.smackx.ox.OpenPgpFingerprint;
import org.jivesoftware.smackx.ox.OpenPgpMessage;
import org.jivesoftware.smackx.ox.OpenPgpSelf;
import org.jivesoftware.smackx.ox.element.CryptElement;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.element.SignElement;
import org.jivesoftware.smackx.ox.element.SigncryptElement;
import org.jivesoftware.smackx.ox.exception.OpenPgpException;
import org.jivesoftware.smackx.ox.internal.KeyRingMerger;
import org.jivesoftware.smackx.ox.internal.OpenPgpKeyUtil;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;
import org.jivesoftware.smackx.pubsub.PubSubException.NotALeafNodeException;
import org.jivesoftware.smackx.pubsub.PubSubException.NotAPubSubNodeException;

import org.bouncycastle.bcpg.KeyIdentifier;
import org.bouncycastle.bcpg.sig.PreferredAlgorithms;
import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPPublicKeyRing;
import org.bouncycastle.openpgp.PGPPublicKeyRingCollection;
import org.bouncycastle.openpgp.PGPSecretKey;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.bouncycastle.openpgp.PGPSecretKeyRingCollection;
import org.bouncycastle.openpgp.api.MessageEncryptionMechanism;
import org.bouncycastle.openpgp.api.OpenPGPCertificate;
import org.bouncycastle.openpgp.api.OpenPGPCertificate.OpenPGPComponentKey;
import org.bouncycastle.openpgp.api.OpenPGPKey;
import org.bouncycastle.openpgp.api.OpenPGPKeyMaterialProvider.OpenPGPCertificateProvider;
import org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator;
import org.bouncycastle.util.io.Streams;
import org.jxmpp.jid.BareJid;
import org.pgpainless.PGPainless;
import org.pgpainless.algorithm.CompressionAlgorithm;
import org.pgpainless.algorithm.DocumentSignatureType;
import org.pgpainless.algorithm.EncryptionPurpose;
import org.pgpainless.algorithm.HashAlgorithm;
import org.pgpainless.algorithm.SymmetricKeyAlgorithm;
import org.pgpainless.algorithm.negotiation.SymmetricKeyAlgorithmNegotiator;
import org.pgpainless.decryption_verification.ConsumerOptions;
import org.pgpainless.decryption_verification.DecryptionStream;
import org.pgpainless.decryption_verification.MessageMetadata;
import org.pgpainless.decryption_verification.SignatureVerification;
import org.pgpainless.encryption_signing.EncryptionOptions;
import org.pgpainless.encryption_signing.EncryptionResult;
import org.pgpainless.encryption_signing.EncryptionStream;
import org.pgpainless.encryption_signing.ProducerOptions;
import org.pgpainless.encryption_signing.SigningOptions;
import org.pgpainless.key.info.KeyRingInfo;
import org.pgpainless.policy.Policy;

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

    /**
     * {@inheritDoc}
     * <p>
     * The message is encrypted to all trusted keys that are announced by the recipients, and to our signing key. The ones that
     * can not be used, for example because they are expired or revoked, are skipped. Every recipient, except our own JID, needs
     * to have at least one key that can be used.
     * </p>
     */
    @Override
    public byte[] signAndEncrypt(OpenPgpEncryptionRequest request) throws OpenPgpException {
        try {
            OpenPgpStore store = getStore();
            List<OpenPgpContact> contacts = new ArrayList<>(request.getRecipients().size());
            for (BareJid recipient : request.getRecipients()) {
                contacts.add(store.getOpenPgpContact(recipient));
            }
            ByteArrayOutputStream cipherText = new ByteArrayOutputStream();
            signAndEncryptInternal(new ByteArrayInputStream(request.getContent()), cipherText,
                    new OpenPgpSelf(request.getOwnJid(), store), contacts);
            return cipherText.toByteArray();
        } catch (PGPException e) {
            // Tells, for example, which recipient has no trusted key.
            throw new OpenPgpException(e.getMessage(), e);
        } catch (IOException | RuntimeException e) {
            // PGPainless and Bouncy Castle use unchecked exceptions to report malformed or unsupported keys.
            throw new OpenPgpException("Could not create the OpenPGP message", e);
        }
    }

    /**
     * {@inheritDoc}
     * <p>
     * The merged version only contains what is signed by the key itself, hence it lacks certifications made by others.
     * </p>
     */
    @Override
    public byte[] mergeOwnKey(OpenPgpFingerprint fingerprint, byte[] ownKey, byte[] publishedKey) throws OpenPgpException {
        // Do not publish something that no contact would accept.
        try {
            PGPPublicKeyRing ownKeys = new PGPPublicKeyRing(ownKey, new BcKeyFingerprintCalculator());
            if (!fingerprint.equals(OpenPgpKeyUtil.getFingerprint(ownKeys))) {
                throw new OpenPgpException("Our key does not have the fingerprint " + fingerprint);
            }
        } catch (IOException | RuntimeException e) {
            throw new OpenPgpException("Our key " + fingerprint + " is malformed", e);
        }
        return KeyRingMerger.mergeOwnKey(fingerprint, ownKey, publishedKey);
    }

    /**
     * Sign a {@link SigncryptElement} using our signing key and encrypt it for all {@code recipients} and ourselves.
     *
     * @param element {@link SigncryptElement} which contains a payload which will be transmitted.
     * @param self our own OpenPGP identity.
     * @param recipients recipients identities.
     *
     * @return signed and encrypted {@link SigncryptElement} as a {@link OpenPgpElement}, along with
     * {@link EncryptionResult} about the encryption/signatures.
     *
     * @throws IOException IO is dangerous
     * @throws PGPException PGP is brittle
     */
    public OpenPgpElementAndMetadata signAndEncrypt(SigncryptElement element, OpenPgpSelf self, Collection<OpenPgpContact> recipients)
            throws IOException, PGPException {
        try {
            ByteArrayOutputStream cipherText = new ByteArrayOutputStream();
            EncryptionResult result = signAndEncryptInternal(element.toInputStream(), cipherText, self, recipients);
            return new OpenPgpElementAndMetadata(new OpenPgpElement(cipherText.toByteArray()), result);
        } catch (RuntimeException e) {
            // PGPainless and Bouncy Castle use unchecked exceptions to report malformed or unsupported keys.
            throw new PGPException("Could not create OpenPGP message", e);
        }
    }

    private EncryptionResult signAndEncryptInternal(InputStream plainText, OutputStream cipherText, OpenPgpSelf self,
            Collection<OpenPgpContact> recipients) throws IOException, PGPException {
        PGPainless api = PGPainless.getInstance();

        // Do this first, so that a missing own key is reported as such.
        SigningOptions signOpts = createSigningOptions(api, self);

        EncryptionOptions encOpts = createEncryptionOptions(api, self, recipients);

        EncryptionStream cipherStream = api.generateMessage()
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

        return cipherStream.getResult();
    }

    /**
     * Sign a {@link SignElement} using our signing key.
     * @param element {@link SignElement} which contains a payload.
     * @param self our OpenPGP identity.
     *
     * @return signed {@link SignElement} as {@link OpenPgpElement}, along with {@link EncryptionResult} about the
     * signatures.
     *
     * @throws IOException IO is dangerous
     * @throws PGPException PGP is brittle
     */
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
        PGPainless api = PGPainless.getInstance();
        InputStream plainText = element.toInputStream();
        ByteArrayOutputStream cipherText = new ByteArrayOutputStream();

        EncryptionStream cipherStream = api.generateMessage()
                .onOutputStream(cipherText)
                .withOptions(ProducerOptions
                        .sign(createSigningOptions(api, self))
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

    /**
     * Encrypt a {@link CryptElement} for all {@code recipients} and ourselves.
     * @param element {@link CryptElement} which contains a payload which will be transmitted.
     * @param self our own OpenPGP identity.
     * @param recipients recipient identities.
     *
     * @return encrypted {@link CryptElement} as an {@link OpenPgpElement}, along with {@link EncryptionResult} about
     * the encryption.
     *
     * @throws IOException IO is dangerous
     * @throws PGPException PGP is brittle
     */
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
        PGPainless api = PGPainless.getInstance();
        InputStream plainText = element.toInputStream();
        ByteArrayOutputStream cipherText = new ByteArrayOutputStream();

        EncryptionOptions encOpts = createEncryptionOptions(api, self, recipients);

        EncryptionStream cipherStream = api.generateMessage()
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

    /**
     * {@inheritDoc}
     * <p>
     * The cause of the exception is a {@link PGPException} or an {@link IOException}. This includes the case that the own keys
     * can not be read from the store.
     * </p>
     */
    @Override
    public PainlessOpenPgpMessage decryptAndOrVerify(OpenPgpDecryptionRequest request) throws OpenPgpException {
        OpenPgpStore store = getStore();
        try {
            return decryptAndOrVerify(request.getConnection(), request.getElement(),
                            new OpenPgpSelf(request.getOwnJid(), store), request.getSenderContact(store));
        } catch (IOException | PGPException e) {
            throw new OpenPgpException("Could not process the OpenPGP message", e);
        }
    }

    /**
     * Decrypt and/or verify signatures on an incoming {@link OpenPgpElement}.
     * If the message is encrypted, this method decrypts it. If it is (also) signed, the signature will be checked.
     * The resulting {@link PainlessOpenPgpMessage} contains the original content element, as well as information about the
     * encryption/signing.
     *
     * @param connection XMPP connection used to fetch any missing keys, or <code>null</code> if only the keys in the store
     * should be used.
     * @param element signed and or encrypted {@link OpenPgpElement}.
     * @param self our OpenPGP identity.
     * @param sender OpenPGP identity of the sender.
     *
     * @return decrypted message as {@link PainlessOpenPgpMessage}.
     *
     * @throws IOException IO is dangerous
     * @throws PGPException PGP is brittle
     */
    public PainlessOpenPgpMessage decryptAndOrVerify(XMPPConnection connection, OpenPgpElement element, final OpenPgpSelf self, final OpenPgpContact sender) throws IOException, PGPException {
        try {
            return decryptAndOrVerifyInternal(connection, element.toInputStream(), self, sender);
        } catch (OpenPgpException e) {
            throw new PGPException(e.getMessage(), e);
        } catch (RuntimeException e) {
            // PGPainless and Bouncy Castle use unchecked exceptions to report malformed or unsupported messages and keys.
            throw new PGPException("Could not process OpenPGP message", e);
        }
    }

    private PainlessOpenPgpMessage decryptAndOrVerifyInternal(XMPPConnection connection, InputStream cipherText, final OpenPgpSelf self, final OpenPgpContact sender) throws IOException, PGPException {
        PGPainless api = createDecryptionApi();
        ByteArrayOutputStream plainText = new ByteArrayOutputStream();
        throwIfNotBinary(cipherText);

        PGPPublicKeyRingCollection announcedPublicKeys = sender.getAnnouncedPublicKeys();
        final boolean areKeysUpToDate = announcedPublicKeys == null;
        if (announcedPublicKeys == null && connection != null) {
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
        OpenPGPCertificateProvider certificateProvider = new OpenPGPCertificateProvider() {

            private int signatures;

            // Only try to fetch the keys once, and also only read them once from the store.
            private boolean updateKeys = !areKeysUpToDate && connection != null;
            private PGPPublicKeyRingCollection anyKeys;

            // Evaluating a key is expensive, hence only do so once per key and message. The value is null if the key does not
            // belong to the sender.
            private final IdentityHashMap<PGPPublicKeyRing, OpenPGPCertificate> certificates = new IdentityHashMap<>();

            @Override
            public OpenPGPCertificate provide(KeyIdentifier keyIdentifier) {
                signatures++;
                if (signatures > MAX_SIGNATURES) {
                    throw new IllegalArgumentException("The message has more than " + MAX_SIGNATURES + " signatures");
                }

                PGPPublicKeyRing key = find(announcedKeys, keyIdentifier);
                if (key != null) {
                    return certificates.computeIfAbsent(key, k -> toCertificate(api, k));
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
                    key = find(anyKeys, keyIdentifier);
                    if (key != null && !certificates.containsKey(key)) {
                        // For example, the User ID could have been revoked. Then the key is no longer one of the sender.
                        certificates.put(key, OpenPgpKeyUtil.hasUserIdOf(key, sender.getJid()) ? toCertificate(api, key) : null);
                    }
                    return certificates.get(key);
                } catch (IOException | PGPException e) {
                    LOGGER.log(Level.WARNING, "Cannot read the stored keys of " + sender.getJid(), e);
                    return null;
                }
            }
        };

        ConsumerOptions consumerOptions = ConsumerOptions.get(api)
                .verifyNotAfter(OpenPgpKeyUtil.getLatestAcceptedDate())
                .setMissingCertificateCallback(certificateProvider)
                // Otherwise some messages can no longer be read, for example if the own key was revoked in the meantime.
                .setAllowDecryptionWithMissingKeyFlags();
        // A message that is only signed can be verified without an own key.
        PGPSecretKeyRingCollection secretKeys = self.getSecretKeys();
        if (secretKeys != null) {
            for (PGPSecretKeyRing key : secretKeys) {
                consumerOptions.addDecryptionKey(api.toKey(key), getStore().getKeyRingProtector());
            }
        }

        DecryptionStream cipherStream = api.processMessage()
                .onInputStream(cipherText)
                .withOptions(consumerOptions);

        // A small message can be decompressed to an arbitrary amount of data.
        Streams.pipeAllLimited(cipherStream, MAX_DECRYPTED_SIZE, plainText);

        cipherText.close();
        cipherStream.close();
        plainText.close();

        MessageMetadata info = cipherStream.getMetadata();
        throwIfSignedOutsideOfEncryption(info);
        throwIfIssuerIsAmbiguous(info);

        OpenPgpMessage.State state;
        if (info.getHasSignature()) {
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

        return new PainlessOpenPgpMessage(plainText.toByteArray(), state, info);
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
     * Ensure that PGPainless evaluated the key which made the signature.
     * <p>
     * PGPainless 2.0.5 verifies a signature with the key that the packet in front of the content names, but checks if this
     * key is allowed to sign with the key that the signature names first. Both can be different, so someone who obtained the
     * secret part of a subkey could still sign messages as the contact after the contact revoked this subkey.
     * </p>
     *
     * @param metadata the metadata of a message.
     * @throws PGPException if a signature names another key than the one which made it.
     */
    private static void throwIfIssuerIsAmbiguous(MessageMetadata metadata) throws PGPException {
        for (SignatureVerification verification : metadata.getVerifiedSignatures()) {
            KeyIdentifier signingKey = verification.getSigningKey().getKeyIdentifier();
            List<KeyIdentifier> issuers = verification.getSignature().getKeyIdentifiers();
            boolean isAmbiguous = issuers.isEmpty();
            for (KeyIdentifier issuer : issuers) {
                isAmbiguous |= !issuer.matchesExplicit(signingKey);
            }
            if (isAmbiguous) {
                throw new PGPException("The signature of the key " + signingKey + " names the issuers " + issuers);
            }
        }
    }

    private static PGPPublicKeyRing find(PGPPublicKeyRingCollection keys, KeyIdentifier keyIdentifier) {
        if (keys != null) {
            for (PGPPublicKeyRing key : keys) {
                // Other versions are not supported by XEP-0373, hence their signatures count as made by an unknown key.
                if (key.getPublicKey().getVersion() == 4 && key.getPublicKey(keyIdentifier) != null) {
                    return key;
                }
            }
        }
        return null;
    }

    private static OpenPGPCertificate toCertificate(PGPainless api, PGPPublicKeyRing key) {
        return api.toCertificate(OpenPgpKeyUtil.withoutInvalidUserIds(key));
    }

    /**
     * PGPainless keeps some packets in front of the content in memory. As a message can be compressed, a small one is able to
     * contain a large amount of them.
     *
     * @return a PGPainless instance that does not decompress more than what is required for the maximum size of the content.
     */
    private static PGPainless createDecryptionApi() {
        PGPainless api = PGPainless.getInstance();
        Policy policy = api.getAlgorithmPolicy();
        long limit = MAX_DECRYPTED_SIZE + 64 * 1024;
        Long policyLimit = policy.getMaxDecompressedDataSize();
        if (policyLimit != null) {
            limit = Math.min(limit, policyLimit);
        }
        return new PGPainless(api.getImplementation(), policy.copy().withMaxDecompressedDataSize(limit).build());
    }


    /**
     * Sign the message with all signing keys of our key that can be used. PGPainless would use all signing keys, and fail if
     * the secret part of one of them is not available, for example because it is stored on a smart card.
     *
     * @param api the PGPainless instance.
     * @param self our identity.
     * @return the options to sign the message.
     * @throws IOException IO is dangerous
     * @throws PGPException if there is no usable key.
     */
    private SigningOptions createSigningOptions(PGPainless api, OpenPgpSelf self) throws IOException, PGPException {
        PGPSecretKeyRing key = self.getSigningKeyRing();
        // The recipients ignore signatures of a key without our User ID.
        List<PGPSecretKey> signingKeys = key != null && OpenPgpKeyUtil.hasUserIdOf(key, self.getJid())
                ? OpenPgpKeyUtil.getUsableSigningKeys(key) : Collections.<PGPSecretKey>emptyList();
        if (signingKeys.isEmpty()) {
            throw new PGPException("There is no key of " + self.getJid() + " that can be used to sign");
        }

        OpenPGPKey openPgpKey = api.toKey(OpenPgpKeyUtil.withoutInvalidUserIds(key));
        SigningOptions signingOptions = SigningOptions.get(api);
        // Otherwise PGPainless would use SHA-3 if our key prefers it. It is not part of RFC 4880, so others may not support it.
        signingOptions.overrideHashAlgorithm(HashAlgorithm.SHA512);
        for (PGPSecretKey signingKey : signingKeys) {
            signingOptions.addInlineSignature(getStore().getKeyRingProtector(),
                    openPgpKey.getSecretKey(signingKey.getKeyIdentifier()), null, DocumentSignatureType.BINARY_DOCUMENT);
        }
        return signingOptions;
    }

    /**
     * Encrypt the message to the recipients, and to ourselves.
     * <p>
     * XEP-0373 is based on RFC 4880, which only knows version 1 of the Symmetrically Encrypted Integrity Protected Data
     * packet. Hence never use version 2 (RFC 9580) or the OCB Encrypted Data packet of LibrePGP, even if all the keys of the
     * recipients claim to support it, as those keys may also be used by other, older, clients of the recipient.
     * </p>
     *
     * @param api the PGPainless instance.
     * @param self our identity.
     * @param recipients the recipients.
     * @return the options to encrypt the message.
     * @throws IOException IO is dangerous
     * @throws PGPException if there is no usable key of a recipient.
     */
    private static EncryptionOptions createEncryptionOptions(PGPainless api, OpenPgpSelf self,
            Collection<OpenPgpContact> recipients) throws IOException, PGPException {
        EncryptionOptions encryptionOptions = EncryptionOptions.encryptCommunications(api);
        List<Set<SymmetricKeyAlgorithm>> preferredAlgorithms = new ArrayList<>();
        for (OpenPgpContact recipient : recipients) {
            boolean foundUsableKey = addRecipient(api, encryptionOptions, preferredAlgorithms, recipient);
            // Our own keys do not have to be announced to send a message to ourselves.
            if (!foundUsableKey && !recipient.getJid().equals(self.getJid())) {
                throwNoUsableKey(recipient);
            }
        }
        if (!addRecipient(api, encryptionOptions, preferredAlgorithms, self)) {
            throwNoUsableKey(self);
        }

        // Do not let PGPainless choose the algorithm, as it throws if one of the keys prefers an unknown algorithm.
        SymmetricKeyAlgorithm algorithm = SymmetricKeyAlgorithmNegotiator.byPopularity().negotiate(
                api.getAlgorithmPolicy().getMessageEncryptionAlgorithmPolicy().getSymmetricAlgorithmPolicy(), null,
                preferredAlgorithms);
        return encryptionOptions.overrideEncryptionMechanism(
                MessageEncryptionMechanism.integrityProtected(algorithm.getAlgorithmId()));
    }

    /**
     * Encrypt the message to all trusted keys of the contact, except the ones which can not be used, for example because
     * they are expired or revoked.
     *
     * @param api the PGPainless instance.
     * @param encryptionOptions the options to add the keys to.
     * @param preferredAlgorithms the list to add the preferred algorithms of the keys to.
     * @param contact the contact.
     * @throws IOException IO is dangerous
     * @throws PGPException PGP is brittle
     * @return <code>true</code> if there is at least one key that can be used.
     */
    private static boolean addRecipient(PGPainless api, EncryptionOptions encryptionOptions,
            List<Set<SymmetricKeyAlgorithm>> preferredAlgorithms, OpenPgpContact contact) throws IOException, PGPException {
        boolean foundUsableKey = false;
        PGPPublicKeyRingCollection keys = contact.getTrustedAnnouncedKeys();
        if (keys != null) {
            for (PGPPublicKeyRing key : keys) {
                boolean isUsable = false;
                RuntimeException exception = null;
                try {
                    OpenPGPCertificate certificate = toCertificate(api, key);
                    KeyRingInfo info = api.inspect(certificate);
                    isUsable = info.isUsableForEncryption(EncryptionPurpose.COMMUNICATIONS);
                    if (isUsable) {
                        encryptionOptions.addRecipient(certificate);
                        for (OpenPGPComponentKey subkey : info.getEncryptionSubkeys(EncryptionPurpose.COMMUNICATIONS)) {
                            preferredAlgorithms.add(getPreferredAlgorithms(subkey));
                        }
                        foundUsableKey = true;
                    }
                } catch (RuntimeException e) {
                    // PGPainless and Bouncy Castle use unchecked exceptions to report malformed or unsupported keys.
                    isUsable = false;
                    exception = e;
                }
                if (!isUsable) {
                    LOGGER.log(Level.WARNING, "Not encrypting to the key " + OpenPgpKeyUtil.getFingerprint(key) + " of "
                            + contact.getJid() + ", as it can not be used to encrypt", exception);
                }
            }
        }
        return foundUsableKey;
    }

    private static void throwNoUsableKey(OpenPgpContact contact) throws PGPException {
        throw new PGPException("There is no trusted key of " + contact.getJid() + " that can be used to encrypt");
    }

    private static Set<SymmetricKeyAlgorithm> getPreferredAlgorithms(OpenPGPComponentKey key) {
        Set<SymmetricKeyAlgorithm> algorithms = EnumSet.noneOf(SymmetricKeyAlgorithm.class);
        PreferredAlgorithms preferredAlgorithms = key.getSymmetricCipherPreferences();
        if (preferredAlgorithms != null) {
            for (int algorithmId : preferredAlgorithms.getPreferences()) {
                SymmetricKeyAlgorithm algorithm = SymmetricKeyAlgorithm.fromId(algorithmId);
                if (algorithm != null) {
                    algorithms.add(algorithm);
                }
            }
        }
        return algorithms;
    }
}
