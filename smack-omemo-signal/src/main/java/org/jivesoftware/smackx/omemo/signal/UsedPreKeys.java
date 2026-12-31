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
package org.jivesoftware.smackx.omemo.signal;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

import org.jivesoftware.smackx.omemo.internal.OmemoDevice;

import org.jxmpp.jid.BareJid;
import org.whispersystems.libsignal.IdentityKey;
import org.whispersystems.libsignal.state.PreKeyRecord;

/**
 * The preKeys that were used recently. They are neither stored nor published any more, but others may have fetched our
 * bundle before, and used the same preKey for a message that we did not receive yet.
 * <p>
 * The number of keys is not limited, as everybody could use that to make us drop a certain key. But it can not become
 * large, as every key has to be published before it can be used. The monitor of the OmemoManager has to be held to use
 * this class.
 * </p>
 */
final class UsedPreKeys {

    private final Map<Integer, UsedPreKey> preKeys = new HashMap<>();

    private final LongSupplier clock;

    /**
     * The identity key our preKeys belong to.
     */
    private IdentityKey identityKey;

    UsedPreKeys(LongSupplier clock) {
        this.clock = clock;
    }

    /**
     * Add a preKey that was used, and is about to be deleted from the store.
     *
     * @param identityKey our current identity key.
     * @param preKey the preKey.
     */
    void add(IdentityKey identityKey, PreKeyRecord preKey) {
        if (!identityKey.equals(this.identityKey)) {
            preKeys.clear();
            this.identityKey = identityKey;
        }
        UsedPreKey usedPreKey = preKeys.get(preKey.getId());
        if (usedPreKey != null && Arrays.equals(usedPreKey.preKey.serialize(), preKey.serialize())) {
            // It could not be deleted from the store when it was used before, so it is still part of our bundle.
            usedPreKey.unpublished = false;
            return;
        }
        preKeys.put(preKey.getId(), new UsedPreKey(preKey));
    }

    /**
     * Get a used preKey.
     *
     * @param identityKey our current identity key.
     * @param preKeyId the id of the preKey.
     * @return the preKey, or <code>null</code> if it is not kept any more.
     */
    PreKeyRecord get(IdentityKey identityKey, int preKeyId) {
        removeExpired();
        UsedPreKey preKey = preKeys.get(preKeyId);
        return preKey != null && identityKey.equals(this.identityKey) ? preKey.preKey : null;
    }

    /**
     * Remember that a session was established using a preKey.
     *
     * @param preKeyId the id of the preKey.
     * @param ratchetKey the first ratchet key of the other side. It is the same for all messages that can establish the
     *        session, and unlike the base key, it is authenticated.
     * @param session the session.
     * @param senderKnown <code>true</code> if we knew the identity key of the device before.
     * @return those sessions that now turned out to share their preKey with another one.
     */
    List<Session> addSession(int preKeyId, byte[] ratchetKey, Session session, boolean senderKnown) {
        List<Session> sharingSessions = new ArrayList<>();
        UsedPreKey preKey = preKeys.get(preKeyId);
        if (preKey == null) {
            return sharingSessions;
        }

        Senders senders = preKey.senders.computeIfAbsent(ByteBuffer.wrap(ratchetKey), key -> new Senders());
        senders.jids.add(session.device.getJid());
        senders.known |= senderKnown;
        if (preKey.firstSession == null) {
            preKey.firstSession = session;
            return sharingSessions;
        }
        if (!preKey.shared) {
            preKey.shared = true;
            sharingSessions.add(preKey.firstSession);
        }
        sharingSessions.add(session);
        return sharingSessions;
    }

    /**
     * Check if a preKey was used and is still kept.
     *
     * @param preKeyId the id of the preKey.
     * @return <code>true</code> if the preKey is kept.
     */
    boolean contains(int preKeyId) {
        return preKeys.containsKey(preKeyId);
    }

    /**
     * Check if a message that would establish a new session belongs to one that was already established.
     *
     * @param preKeyId the id of the preKey.
     * @param ratchetKey the first ratchet key of the other side.
     * @param sender the device of the other side.
     * @param senderKnown <code>true</code> if we know the identity key of the sender. If all previous senders were
     *        unknown, then they are ignored in this case, except for the same JID. Otherwise, a copy from somebody else
     *        would prevent us from reading the original. As the identity key does not prove who the sender is, a copy is
     *        not detected if the original was the first message of its sender.
     * @return <code>true</code> if there was such a session.
     */
    boolean isRepetition(int preKeyId, byte[] ratchetKey, OmemoDevice sender, boolean senderKnown) {
        UsedPreKey preKey = preKeys.get(preKeyId);
        Senders senders = preKey != null ? preKey.senders.get(ByteBuffer.wrap(ratchetKey)) : null;
        return senders != null && (!senderKnown || senders.known || senders.jids.contains(sender.getJid()));
    }

    /**
     * Has to be called after our bundle was published. The used preKeys that are not part of it expire a fixed time after
     * that. The others could not be deleted from the store, and can still be used by everybody.
     *
     * @param publishedPreKeys the public preKeys in the bundle, by their id.
     * @param keepMillis the time to keep the preKeys.
     */
    void onBundlePublished(Map<Integer, byte[]> publishedPreKeys, long keepMillis) {
        long expirationMillis = clock.getAsLong() + keepMillis;
        for (UsedPreKey preKey : preKeys.values()) {
            // The id is not sufficient, as it may be used again for a new preKey, for example after our keys were purged.
            byte[] publishedPreKey = publishedPreKeys.get(preKey.preKey.getId());
            if (Arrays.equals(publishedPreKey, preKey.preKey.getKeyPair().getPublicKey().serialize())) {
                preKey.unpublished = false;
            } else if (!preKey.unpublished) {
                preKey.unpublished = true;
                preKey.expirationMillis = expirationMillis;
            }
        }
    }

    void removeExpired() {
        long nowMillis = clock.getAsLong();
        preKeys.values().removeIf(preKey -> preKey.unpublished && nowMillis >= preKey.expirationMillis);
    }

    private static final class Senders {

        private final Set<BareJid> jids = new HashSet<>();

        /**
         * Set if we knew the identity key of one of them before.
         */
        private boolean known;
    }

    /**
     * A session with a device, which can have several of them.
     */
    static final class Session {

        final OmemoDevice device;

        /**
         * The base key of the other side, by which libsignal distinguishes the sessions.
         */
        final ByteBuffer baseKey;

        Session(OmemoDevice device, byte[] baseKey) {
            this.device = device;
            this.baseKey = ByteBuffer.wrap(baseKey);
        }
    }

    private static final class UsedPreKey {

        private final PreKeyRecord preKey;

        /**
         * The senders of the messages that established a session, by their ratchet key.
         */
        private final Map<ByteBuffer, Senders> senders = new HashMap<>();

        private Session firstSession;
        private boolean shared;

        /**
         * Set if this preKey is no longer part of our published bundle.
         */
        private boolean unpublished;
        private long expirationMillis;

        private UsedPreKey(PreKeyRecord preKey) {
            this.preKey = preKey;
        }
    }
}
