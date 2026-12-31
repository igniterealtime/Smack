/*
 *
 * Copyright 2026 Florian Schmaus
 *
 * This file is part of smack-omemo-signal.
 *
 * smack-omemo-signal is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301  USA
 */
package org.jivesoftware.smackx.omemo;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.packet.IQ;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.parsing.SmackParsingException;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.test.util.Whitebox;
import org.jivesoftware.smack.util.PacketParserUtils;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.disco.packet.DiscoverInfo;
import org.jivesoftware.smackx.omemo.element.OmemoBundleElement;
import org.jivesoftware.smackx.omemo.element.OmemoBundleElement_VAxolotl;
import org.jivesoftware.smackx.omemo.element.OmemoElement;
import org.jivesoftware.smackx.omemo.element.OmemoElement_VAxolotl;
import org.jivesoftware.smackx.omemo.element.OmemoHeaderElement_VAxolotl;
import org.jivesoftware.smackx.omemo.element.OmemoKeyElement;
import org.jivesoftware.smackx.omemo.exceptions.CorruptedOmemoKeyException;
import org.jivesoftware.smackx.omemo.exceptions.CryptoFailedException;
import org.jivesoftware.smackx.omemo.exceptions.NoIdentityKeyException;
import org.jivesoftware.smackx.omemo.exceptions.NoRawSessionException;
import org.jivesoftware.smackx.omemo.internal.OmemoDevice;
import org.jivesoftware.smackx.omemo.signal.SignalCachingOmemoStore;
import org.jivesoftware.smackx.omemo.signal.SignalFileBasedOmemoStore;
import org.jivesoftware.smackx.omemo.signal.SignalOmemoKeyUtil;
import org.jivesoftware.smackx.omemo.signal.SignalOmemoService;
import org.jivesoftware.smackx.omemo.signal.SignalOmemoStoreConnector;
import org.jivesoftware.smackx.omemo.util.MessageOrOmemoMessage;
import org.jivesoftware.smackx.omemo.util.OmemoConstants;
import org.jivesoftware.smackx.pubsub.NodeExtension;
import org.jivesoftware.smackx.pubsub.packet.PubSub;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jxmpp.JxmppContext;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.JidTestUtil;
import org.jxmpp.jid.parts.Resourcepart;
import org.whispersystems.libsignal.IdentityKeyPair;
import org.whispersystems.libsignal.InvalidKeyException;
import org.whispersystems.libsignal.InvalidMessageException;
import org.whispersystems.libsignal.InvalidVersionException;
import org.whispersystems.libsignal.LegacyMessageException;
import org.whispersystems.libsignal.SessionBuilder;
import org.whispersystems.libsignal.SessionCipher;
import org.whispersystems.libsignal.UntrustedIdentityException;
import org.whispersystems.libsignal.ecc.Curve;
import org.whispersystems.libsignal.protocol.PreKeySignalMessage;
import org.whispersystems.libsignal.protocol.SignalMessage;
import org.whispersystems.libsignal.state.PreKeyRecord;
import org.whispersystems.libsignal.state.SignedPreKeyRecord;
import org.whispersystems.libsignal.state.impl.InMemorySignalProtocolStore;

/**
 * Test how the keys of our device are used and replaced.
 */
public class SignalOmemoKeyHandlingTest extends SmackTestSuite {

    private static final AtomicInteger NEXT_DEVICE_ID = new AtomicInteger(5000);

    private static final SignalOmemoKeyUtil KEY_UTIL = new SignalOmemoKeyUtil();

    private final Peer alice = new Peer(JidTestUtil.BARE_JID_1);
    private final Peer bob = new Peer(JidTestUtil.BARE_JID_2);

    @TempDir
    Path directory;

    private PubSubConnection connection;
    private OmemoManager manager;
    private boolean serviceRegistered;

    @BeforeEach
    public void setUp() throws SmackException, IOException, XMPPException, InterruptedException,
            CorruptedOmemoKeyException {
        if (!OmemoService.isServiceRegistered()) {
            SignalOmemoService.acknowledgeLicense();
            SignalOmemoService.setup();
            serviceRegistered = true;
        }
        connection = new PubSubConnection();
        connection.connect();
        connection.login();
        manager = OmemoManager.getInstanceFor(connection, NEXT_DEVICE_ID.incrementAndGet());
        store().replenishKeys(manager.getOwnDevice());
    }

    @AfterEach
    public void tearDown() {
        // Other tests register the service themselves.
        if (serviceRegistered) {
            OmemoService.resetInstance();
        }
    }

    private static OmemoStore<?, ?, ?, ?, ?, ?, ?, ?, ?> store() {
        return OmemoService.getInstance().getOmemoStoreBackend();
    }

    private boolean hasPreKey(int id) throws IOException {
        return store().loadOmemoPreKeys(manager.getOwnDevice()).containsKey(id);
    }

    @Test
    public void partiallyFilledCacheIsNotComplete() throws IOException, CorruptedOmemoKeyException {
        OmemoDevice device = alice.device;
        SignalFileBasedOmemoStore persistent = new SignalFileBasedOmemoStore(directory.toFile());
        persistent.replenishKeys(device);
        ((OmemoStore<?, ?, ?, ?, ?, ?, ?, ?, ?>) persistent).changeSignedPreKey(device);
        byte[] key = persistent.loadOmemoPreKey(device, 60).serialize();

        SignalCachingOmemoStore store = new SignalCachingOmemoStore(persistent);
        store.loadOmemoPreKey(device, 1);
        store.loadOmemoSignedPreKey(device, 1);

        assertEquals(OmemoConstants.PRE_KEY_COUNT_PER_BUNDLE, store.loadOmemoPreKeys(device).size());
        assertEquals(2, store.loadCurrentOmemoSignedPreKeyId(device));
        store.replenishKeys(device);
        assertArrayEquals(key, persistent.loadOmemoPreKey(device, 60).serialize());
    }

    @Test
    public void rejectedMessageDoesNotChangeSession() throws SmackException, IOException, CorruptedOmemoKeyException,
            CryptoFailedException, NoRawSessionException, InvalidMessageException, InvalidVersionException,
            LegacyMessageException {
        alice.startSession(1);
        alice.assertDecrypted(alice.encrypt());

        alice.startSession(2);
        PreKeySignalMessage message = new PreKeySignalMessage(alice.encrypt());
        byte[] wrongMac = message.getWhisperMessage().serialize();
        wrongMac[wrongMac.length - 1] ^= 1;
        byte[] rejected = new PreKeySignalMessage(message.getMessageVersion(), message.getRegistrationId(),
                message.getPreKeyId(), message.getSignedPreKeyId(), message.getBaseKey(), message.getIdentityKey(),
                new SignalMessage(wrongMac)).serialize();
        assertThrows(NoRawSessionException.class, () -> alice.decrypt(rejected));

        alice.assertDecrypted(message.serialize());
        assertFalse(hasPreKey(2), "The preKey was not removed after it was used");
    }

    @Test
    public void preKeyIdsAreNotReused() throws SmackException, IOException, CorruptedOmemoKeyException,
            InterruptedException {
        // The bundle, and hence the preKeys, stay the same until the whole result is decrypted.
        Message[] messages = new Message[OmemoConstants.PRE_KEY_COUNT_PER_BUNDLE];
        for (int i = 0; i < messages.length; i++) {
            alice.startSession(messages.length - i);
            messages[i] = alice.createMessage(alice.encrypt());
        }
        assertDecrypted(messages);

        assertPublishedPreKeys(101, 200);
        assertEquals(101, store().loadOmemoPreKeys(manager.getOwnDevice()).firstKey());
    }

    @Test
    public void bundleIsPublishedOncePerMamResult() throws SmackException, IOException, CorruptedOmemoKeyException,
            InterruptedException {
        Message[] messages = new Message[3];
        for (int i = 0; i < messages.length; i++) {
            alice.startSession(i + 1);
            messages[i] = alice.createMessage(alice.encrypt());
        }
        assertDecrypted(messages);

        assertPublishedPreKeys(4, 103);
        assertTrue(connection.publishedBundles.isEmpty());
    }

    @Test
    public void bundleIsPublishedAfterDecrypting() throws SmackException, IOException, CorruptedOmemoKeyException,
            CryptoFailedException, NoRawSessionException, InterruptedException {
        alice.startSession(1);
        alice.assertDecrypted(alice.encrypt());

        assertPublishedPreKeys(2, 101);
    }

    @Test
    public void publishingBundleIsRepeatedAfterFailure() throws SmackException, IOException, CorruptedOmemoKeyException,
            CryptoFailedException, NoRawSessionException, InterruptedException {
        connection.rejectPublication = true;
        alice.startSession(1);
        alice.assertDecrypted(alice.encrypt());
        assertPublishedPreKeys(2, 101);
        final OmemoManager monitor = manager;
        synchronized (monitor) {
            assertTrue(manager.bundleState.isPublicationScheduled());
        }

        // Do not wait for the scheduled action.
        connection.rejectPublication = false;
        OmemoService.getInstance().publishOutdatedBundle(manager);
        assertPublishedPreKeys(2, 101);
        OmemoService.getInstance().publishOutdatedBundle(manager);
        assertTrue(connection.publishedBundles.isEmpty());
    }

    @Test
    public void publishingBundleIsDelayedIfKeysCanNotBeLoaded() throws SmackException, InterruptedException {
        OmemoStore<?, ?, ?, ?, ?, ?, ?, ?, ?> originalStore = store();
        final OmemoManager monitor = manager;
        Whitebox.setInternalState(OmemoService.getInstance(), "omemoStore", new SignalCachingOmemoStore() {
            @Override
            public IdentityKeyPair loadOmemoIdentityKeyPair(OmemoDevice userDevice) throws IOException {
                throw new IOException("The key can not be read");
            }
        });
        try {
            synchronized (monitor) {
                manager.bundleState.schedulePublication();
                OmemoService.getInstance().publishOutdatedBundle(manager);
                assertTrue(manager.bundleState.isPublicationScheduled());
                assertTrue(manager.bundleState.getDelayMillis(System.currentTimeMillis()) > 0);
            }
        } finally {
            Whitebox.setInternalState(OmemoService.getInstance(), "omemoStore", originalStore);
        }
        assertTrue(connection.publishedBundles.isEmpty());
    }

    @Test
    public void bundleIsPublishedAfterReconnecting() throws SmackException, IOException, XMPPException,
            CorruptedOmemoKeyException, CryptoFailedException, NoRawSessionException, InterruptedException {
        alice.startSession(1);
        byte[] message = alice.encrypt();
        connection.disconnect();
        alice.assertDecrypted(message);
        // This is what the scheduled action does.
        OmemoService.getInstance().publishOutdatedBundle(manager);
        assertTrue(connection.publishedBundles.isEmpty());

        connection.connect();
        connection.login();
        assertPublishedPreKeys(2, 101);
    }

    @Test
    public void rejectedPublicationIsNotRepeatedAtOnceAfterReconnecting() throws SmackException, IOException, XMPPException,
            CorruptedOmemoKeyException, CryptoFailedException, NoRawSessionException, InterruptedException {
        connection.rejectPublication = true;
        alice.startSession(1);
        alice.assertDecrypted(alice.encrypt());
        assertPublishedPreKeys(2, 101);

        connection.disconnect();
        connection.connect();
        connection.login();
        OmemoService.getInstance().resumeBundlePublication(manager);
        assertNull(connection.publishedBundles.poll(200, TimeUnit.MILLISECONDS));
        final OmemoManager monitor = manager;
        synchronized (monitor) {
            assertTrue(manager.bundleState.isPublicationScheduled());
        }
    }

    @Test
    public void bundleIsNotPublishedAfterPurge() throws SmackException, IOException, CorruptedOmemoKeyException,
            CryptoFailedException, NoRawSessionException, InterruptedException {
        connection.rejectPublication = true;
        alice.startSession(1);
        alice.assertDecrypted(alice.encrypt());
        assertPublishedPreKeys(2, 101);

        manager.purgeEverything();
        // These are the requests that deleted the nodes.
        connection.publishedBundles.clear();
        alice.assertDecrypted(alice.encrypt());
        final OmemoManager monitor = manager;
        synchronized (monitor) {
            assertFalse(manager.bundleState.isPublicationScheduled());
        }
        assertTrue(connection.publishedBundles.isEmpty());
    }

    @Test
    public void bundleIsNotPublishedWithoutKeys() throws SmackException, IOException, CorruptedOmemoKeyException,
            CryptoFailedException, NoRawSessionException, InterruptedException {
        connection.rejectPublication = true;
        alice.startSession(1);
        alice.assertDecrypted(alice.encrypt());
        assertPublishedPreKeys(2, 101);

        store().purgeOwnDeviceKeys(manager.getOwnDevice());
        OmemoService.getInstance().publishOutdatedBundle(manager);
        assertTrue(connection.publishedBundles.isEmpty());
    }

    @Test
    public void preKeyCanBeUsedByTwoDevices() throws SmackException, IOException, CorruptedOmemoKeyException,
            CryptoFailedException, NoRawSessionException, InterruptedException {
        alice.startSession(1);
        bob.startSession(1);
        assertDecrypted(alice.createMessage(alice.encrypt()), bob.createMessage(bob.encrypt()));
        assertPublishedPreKeys(2, 101);

        // The preKey is still kept for another result, or another kind of messages.
        alice.startSession(2);
        bob.startSession(2);
        assertDecrypted(alice.createMessage(alice.encrypt()));
        assertDecrypted(bob.createMessage(bob.encrypt()));

        alice.startSession(3);
        bob.startSession(3);
        alice.assertDecrypted(alice.encrypt());
        assertDecrypted(bob.createMessage(bob.encrypt()));

        alice.assertDecrypted(alice.encrypt());
        bob.assertDecrypted(bob.encrypt());
        assertFalse(hasPreKey(1));
    }

    @Test
    public void usingAllPreKeysDoesNotAffectOtherDevices() throws SmackException, IOException, CorruptedOmemoKeyException {
        Message[] messages = new Message[OmemoConstants.PRE_KEY_COUNT_PER_BUNDLE + 1];
        for (int i = 1; i < messages.length; i++) {
            alice.startSession(i);
            messages[i - 1] = alice.createMessage(alice.encrypt());
        }
        bob.startSession(42);
        messages[messages.length - 1] = bob.createMessage(bob.encrypt());

        assertDecrypted(messages);
    }

    @Test
    public void usedPreKeyIsNotKeptIfDisabled() throws SmackException, IOException, CorruptedOmemoKeyException,
            CryptoFailedException, NoRawSessionException {
        alice.startSession(1);
        bob.startSession(1);
        int hours = OmemoConfiguration.getKeepUsedPreKeysForHours();
        OmemoConfiguration.setKeepUsedPreKeysForHours(0);
        try {
            alice.assertDecrypted(alice.encrypt());
            assertThrows(NoRawSessionException.class, () -> bob.decrypt(bob.encrypt()));
        } finally {
            OmemoConfiguration.setKeepUsedPreKeysForHours(hours);
        }
    }

    @Test
    public void usedPreKeyExpiresAfterBundleWasPublished() throws SmackException, IOException, CorruptedOmemoKeyException,
            CryptoFailedException, NoRawSessionException, InterruptedException {
        Peer carol = new Peer(JidTestUtil.BARE_JID_2);
        alice.startSession(1);
        bob.startSession(1);
        carol.startSession(1);
        connection.rejectPublication = true;
        alice.assertDecrypted(alice.encrypt());
        assertPublishedPreKeys(2, 101);
        int hours = OmemoConfiguration.getKeepUsedPreKeysForHours();
        // Applies as soon as the bundle is published.
        OmemoConfiguration.setKeepUsedPreKeysForHours(0);
        try {
            bob.assertDecrypted(bob.encrypt());

            connection.rejectPublication = false;
            OmemoService.getInstance().publishOutdatedBundle(manager);
            assertPublishedPreKeys(2, 101);
            SignalOmemoStoreConnector connector = Whitebox.getInternalState(OmemoService.getInstance().getOmemoRatchet(manager),
                            "storeConnector", SignalOmemoStoreConnector.class);
            Object usedPreKeys = Whitebox.getInternalState(connector, "usedPreKeys", Object.class);
            assertTrue(Whitebox.getInternalState(usedPreKeys, "preKeys", Map.class).isEmpty());
            assertThrows(NoRawSessionException.class, () -> carol.decrypt(carol.encrypt()));
        } finally {
            OmemoConfiguration.setKeepUsedPreKeysForHours(hours);
        }
    }

    @Test
    public void messageCanNotBeRepeated() throws SmackException, IOException, CorruptedOmemoKeyException,
            CryptoFailedException, NoRawSessionException, InvalidMessageException, InvalidVersionException,
            LegacyMessageException, InvalidKeyException {
        alice.startSession(1);
        byte[] original = alice.encrypt();
        alice.assertDecrypted(original);
        assertThrows(CryptoFailedException.class, () -> alice.decrypt(original));

        // The base key is not authenticated, and there is another encoding that is equivalent.
        PreKeySignalMessage message = new PreKeySignalMessage(original);
        byte[] baseKey = message.getBaseKey().serialize();
        baseKey[baseKey.length - 1] ^= (byte) 0x80;
        byte[] modified = new PreKeySignalMessage(message.getMessageVersion(), message.getRegistrationId(),
                message.getPreKeyId(), message.getSignedPreKeyId(), Curve.decodePoint(baseKey, 0), message.getIdentityKey(),
                message.getWhisperMessage()).serialize();
        assertThrows(NoRawSessionException.class, () -> alice.decrypt(modified));

        // Neither is the device id.
        for (byte[] copy : Arrays.asList(original, modified)) {
            OmemoElement element = bob.createElement(copy);
            assertThrows(NoRawSessionException.class, () -> manager.decrypt(alice.device.getJid(), element));
            assertThrows(NoRawSessionException.class, () -> manager.decrypt(bob.device.getJid(), element));
        }
    }

    @Test
    public void messageCanNotBeRepeatedByPreparedDevice() throws SmackException, IOException, CorruptedOmemoKeyException,
            CryptoFailedException, NoRawSessionException, NoIdentityKeyException, InvalidMessageException,
            InvalidVersionException, LegacyMessageException, InvalidKeyException {
        alice.startSession(1);
        alice.assertDecrypted(alice.encrypt());
        alice.startSession(2);
        byte[] original = alice.encrypt();
        alice.assertDecrypted(original);

        // This message is rejected, but causes the identity key of alice to be stored for the device of bob.
        PreKeySignalMessage message = new PreKeySignalMessage(original);
        bob.startSession(3);
        SignalMessage otherMessage = new PreKeySignalMessage(bob.encrypt()).getWhisperMessage();
        byte[] forged = new PreKeySignalMessage(message.getMessageVersion(), message.getRegistrationId(),
                message.getPreKeyId(), message.getSignedPreKeyId(), message.getBaseKey(), message.getIdentityKey(),
                otherMessage).serialize();
        assertThrows(NoRawSessionException.class, () -> bob.decrypt(forged));
        assertEquals(store().getFingerprint(manager.getOwnDevice(), alice.device),
                store().getFingerprint(manager.getOwnDevice(), bob.device));

        OmemoElement element = bob.createElement(original);
        assertThrows(NoRawSessionException.class, () -> manager.decrypt(bob.device.getJid(), element));
    }

    @Test
    public void copyFromOtherSenderDoesNotAffectOriginal() throws SmackException, IOException, CorruptedOmemoKeyException,
            CryptoFailedException, NoRawSessionException {
        alice.startSession(1);
        alice.assertDecrypted(alice.encrypt());

        alice.startSession(2);
        byte[] message = alice.encrypt();
        manager.decrypt(bob.device.getJid(), bob.createElement(message));
        alice.assertDecrypted(message);
    }

    @Test
    public void managerIsLockedBeforeLibsignal() throws SmackException, IOException, CorruptedOmemoKeyException,
            InterruptedException {
        alice.startSession(1);
        OmemoElement element = alice.createElement(alice.encrypt());
        Message message = alice.createMessage(alice.encrypt());
        connection.bundles.put(alice.device.getBundleNodeName(), alice.createBundle());

        assertManagerIsLockedBeforeLibsignal(() -> manager.decrypt(alice.device.getJid(), element));
        assertManagerIsLockedBeforeLibsignal(() -> decryptMamMessages(message));
        assertManagerIsLockedBeforeLibsignal(() -> {
            manager.rebuildSessionWith(alice.device);
            return null;
        });
    }

    /**
     * libsignal requires the manager while it holds a global lock. So waiting for that lock without holding the monitor
     * of the manager means that there can be a deadlock.
     *
     * @param callable something that uses libsignal.
     * @throws InterruptedException if the test is interrupted.
     */
    private void assertManagerIsLockedBeforeLibsignal(Callable<?> callable) throws InterruptedException {
        FutureTask<?> task = new FutureTask<>(callable);
        Thread thread = new Thread(task);
        ThreadInfo info;
        synchronized (SessionCipher.SESSION_LOCK) {
            thread.start();
            do {
                Thread.sleep(1);
                info = ManagementFactory.getThreadMXBean().getThreadInfo(new long[] { thread.getId() }, true, false)[0];
                if (task.isDone()) {
                    fail("libsignal was not used, the result is " + assertDoesNotThrow(() -> task.get()));
                }
            } while (info == null || info.getLockInfo() == null
                    || info.getLockInfo().getIdentityHashCode() != System.identityHashCode(SessionCipher.SESSION_LOCK));
        }
        thread.join();
        assertDoesNotThrow(() -> task.get());
        assertTrue(Arrays.stream(info.getLockedMonitors())
                .anyMatch(monitor -> monitor.getIdentityHashCode() == System.identityHashCode(manager)));
    }

    private List<MessageOrOmemoMessage> decryptMamMessages(Message... messages) throws SmackException.NotLoggedInException,
            IOException {
        return OmemoService.getInstance().decryptMamMessages(new OmemoManager.LoggedInOmemoManager(manager),
                Arrays.asList(messages));
    }

    private void assertDecrypted(Message... messages) throws SmackException.NotLoggedInException, IOException {
        for (MessageOrOmemoMessage message : decryptMamMessages(messages)) {
            assertTrue(message.isOmemoMessage());
        }
    }

    /**
     * Wait until our bundle is published.
     *
     * @param firstId the lowest id of the preKeys in the bundle.
     * @param lastId the highest id of the preKeys in the bundle.
     * @throws InterruptedException if the test is interrupted.
     */
    private void assertPublishedPreKeys(int firstId, int lastId) throws InterruptedException {
        String bundle = connection.publishedBundles.poll(30, TimeUnit.SECONDS);
        assertNotNull(bundle, "The bundle was not published");
        Set<Integer> ids = new HashSet<>();
        Matcher matcher = Pattern.compile("preKeyId='([0-9]+)'").matcher(bundle);
        while (matcher.find()) {
            ids.add(Integer.valueOf(matcher.group(1)));
        }
        assertEquals(IntStream.rangeClosed(firstId, lastId).boxed().collect(Collectors.toSet()), ids);
    }

    /**
     * A device of somebody else, which does not use Smack.
     */
    private final class Peer {

        private final OmemoDevice device;
        private final InMemorySignalProtocolStore store = new InMemorySignalProtocolStore(
                KEY_UTIL.generateOmemoIdentityKeyPair(), 0);

        /**
         * The unencrypted key and authentication tag.
         */
        private final byte[] messageKey = new byte[32];

        private Peer(BareJid jid) {
            device = new OmemoDevice(jid, NEXT_DEVICE_ID.incrementAndGet());
        }

        OmemoBundleElement createBundle() throws CorruptedOmemoKeyException {
            SignedPreKeyRecord signedPreKey = KEY_UTIL.generateOmemoSignedPreKey(store.getIdentityKeyPair(), 1);
            store.storeSignedPreKey(1, signedPreKey);
            TreeMap<Integer, PreKeyRecord> preKeys = KEY_UTIL.generateOmemoPreKeys(1, 5);
            preKeys.forEach(store::storePreKey);
            return new OmemoBundleElement_VAxolotl(1, KEY_UTIL.signedPreKeyPublicForBundle(signedPreKey),
                    signedPreKey.getSignature(), KEY_UTIL.identityKeyForBundle(store.getIdentityKeyPair().getPublicKey()),
                    KEY_UTIL.preKeyPublicKeysForBundle(preKeys));
        }

        Message createMessage(byte[] encryptedKey) {
            return StanzaBuilder.buildMessage().from(device.getJid()).addExtension(createElement(encryptedKey)).build();
        }

        /**
         * Start a new session using the keys our device currently offers.
         *
         * @param preKeyId the preKey to use.
         * @throws IOException if an I/O error occurs.
         * @throws CorruptedOmemoKeyException if a key is corrupted.
         */
        void startSession(int preKeyId) throws IOException, CorruptedOmemoKeyException {
            OmemoDevice ourDevice = manager.getOwnDevice();
            try {
                new SessionBuilder(store, SignalOmemoStoreConnector.asAddress(ourDevice)).process(
                        KEY_UTIL.bundleFromOmemoBundle(store().packOmemoBundle(ourDevice), ourDevice, preKeyId));
            } catch (InvalidKeyException | UntrustedIdentityException e) {
                throw new AssertionError(e);
            }
        }

        byte[] encrypt() {
            try {
                return new SessionCipher(store, SignalOmemoStoreConnector.asAddress(manager.getOwnDevice()))
                        .encrypt(messageKey).serialize();
            } catch (UntrustedIdentityException e) {
                throw new AssertionError(e);
            }
        }

        OmemoElement createElement(byte[] encryptedKey) {
            boolean preKey = true;
            try {
                new PreKeySignalMessage(encryptedKey);
            } catch (InvalidMessageException | InvalidVersionException e) {
                preKey = false;
            }
            return new OmemoElement_VAxolotl(new OmemoHeaderElement_VAxolotl(device.getDeviceId(),
                    Collections.singletonList(new OmemoKeyElement(encryptedKey, manager.getDeviceId(), preKey)),
                    new byte[12]), null);
        }

        OmemoMessage.Received decrypt(byte[] encryptedKey) throws SmackException.NotLoggedInException, IOException,
                CorruptedOmemoKeyException, NoRawSessionException, CryptoFailedException {
            return manager.decrypt(device.getJid(), createElement(encryptedKey));
        }

        void assertDecrypted(byte[] encryptedKey) throws SmackException.NotLoggedInException, IOException,
                CorruptedOmemoKeyException, NoRawSessionException, CryptoFailedException {
            assertArrayEquals(new byte[16], decrypt(encryptedKey).getKey());
        }
    }

    /**
     * A connection to a PubSub service.
     */
    private static final class PubSubConnection extends DummyConnection {

        private final Map<String, OmemoBundleElement> bundles = new HashMap<>();
        private final BlockingQueue<String> publishedBundles = new LinkedBlockingQueue<>();
        private volatile boolean rejectPublication;

        @Override
        protected void shutdown() {
            super.shutdown();
            connected = false;
        }

        @Override
        protected void loginInternal(String username, String password, Resourcepart resource) throws XMPPException {
            super.loginInternal(username, password, resource);
            callConnectionAuthenticatedListener(false);
        }

        @Override
        protected void sendInternal(TopLevelStreamElement element) {
            if (!(element instanceof IQ) || !((IQ) element).isRequestIQ()) {
                return;
            }

            IQ request = (IQ) element;
            String result;
            String type = "result";
            if (request.getType() == IQ.Type.set) {
                publishedBundles.add(request.toXML().toString());
                result = "";
                if (rejectPublication) {
                    type = "error";
                    result = "<error type='wait'><resource-constraint xmlns='urn:ietf:params:xml:ns:xmpp-stanzas'/></error>";
                }
            } else if (request instanceof DiscoverInfo) {
                result = "<query xmlns='http://jabber.org/protocol/disco#info'><identity category='pubsub' type='leaf'/></query>";
            } else {
                String node = ((NodeExtension) ((PubSub) request).getExtensions().get(0)).getNode();
                OmemoBundleElement bundle = bundles.get(node);
                String item = bundle != null ? "<item id='1'>" + bundle.toXML() + "</item>" : "";
                result = "<pubsub xmlns='http://jabber.org/protocol/pubsub'><items node='" + node + "'>" + item
                        + "</items></pubsub>";
            }
            String response = "<iq xmlns='jabber:client' type='" + type + "' id='" + request.getStanzaId() + "'"
                    + (request.getTo() != null ? " from='" + request.getTo() + "'" : "") + " to='" + getUser() + "'>" + result + "</iq>";
            try {
                processStanza(PacketParserUtils.parseStanza(PacketParserUtils.getParserFor(response), XmlEnvironment.EMPTY,
                        JxmppContext.getDefaultContext()));
            } catch (XmlPullParserException | IOException | SmackParsingException e) {
                throw new AssertionError(e);
            }
        }
    }
}
