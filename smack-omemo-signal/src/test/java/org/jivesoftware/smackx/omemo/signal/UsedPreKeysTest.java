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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.Map;

import org.jivesoftware.smackx.omemo.internal.OmemoDevice;

import org.junit.jupiter.api.Test;
import org.jxmpp.jid.JidTestUtil;
import org.whispersystems.libsignal.IdentityKey;
import org.whispersystems.libsignal.state.PreKeyRecord;

public class UsedPreKeysTest {

    private static final SignalOmemoKeyUtil KEY_UTIL = new SignalOmemoKeyUtil();

    private final IdentityKey identityKey = KEY_UTIL.generateOmemoIdentityKeyPair().getPublicKey();
    private final PreKeyRecord preKey = KEY_UTIL.generateOmemoPreKeys(5, 1).get(5);

    /**
     * Contains a different preKey with the same id.
     */
    private final Map<Integer, byte[]> otherPreKeys = KEY_UTIL.preKeyPublicKeysForBundle(KEY_UTIL.generateOmemoPreKeys(5, 2));

    private long nowMillis = 1000;

    private final UsedPreKeys usedPreKeys = new UsedPreKeys(() -> nowMillis);

    @Test
    public void preKeyExpiresAfterBundleWasPublished() {
        usedPreKeys.add(identityKey, preKey);
        nowMillis += 1000000;
        assertSame(preKey, usedPreKeys.get(identityKey, 5));

        usedPreKeys.onBundlePublished(otherPreKeys, 1000);
        nowMillis += 500;
        // This does not start anew.
        usedPreKeys.onBundlePublished(otherPreKeys, 1000);
        nowMillis += 499;
        assertSame(preKey, usedPreKeys.get(identityKey, 5));
        nowMillis++;
        assertNull(usedPreKeys.get(identityKey, 5));
    }

    @Test
    public void preKeyDoesNotExpireWhilePublished() {
        Map<Integer, byte[]> publishedPreKeys = KEY_UTIL.preKeyPublicKeysForBundle(Collections.singletonMap(5, preKey));
        usedPreKeys.add(identityKey, preKey);
        usedPreKeys.onBundlePublished(publishedPreKeys, 1000);
        nowMillis += 1000;
        assertSame(preKey, usedPreKeys.get(identityKey, 5));

        usedPreKeys.onBundlePublished(otherPreKeys, 1000);
        nowMillis += 999;
        usedPreKeys.onBundlePublished(publishedPreKeys, 1000);
        nowMillis += 1000;
        assertSame(preKey, usedPreKeys.get(identityKey, 5));

        usedPreKeys.onBundlePublished(otherPreKeys, 1000);
        nowMillis += 1000;
        assertNull(usedPreKeys.get(identityKey, 5));
    }

    /**
     * This happens if the preKey could not be deleted from the store.
     */
    @Test
    public void preKeyCanBeAddedAgain() {
        byte[] ratchetKey = { 1, 2, 3 };
        OmemoDevice device = new OmemoDevice(JidTestUtil.BARE_JID_1, 1);
        usedPreKeys.add(identityKey, preKey);
        usedPreKeys.addSession(5, ratchetKey, device, true);
        usedPreKeys.onBundlePublished(otherPreKeys, 1000);
        nowMillis += 999;

        usedPreKeys.add(identityKey, preKey);
        assertTrue(usedPreKeys.isRepetition(5, ratchetKey, device, true));
        // It expires after a bundle without it was published.
        nowMillis += 1000;
        assertSame(preKey, usedPreKeys.get(identityKey, 5));
        usedPreKeys.onBundlePublished(otherPreKeys, 1000);
        nowMillis += 1000;
        assertNull(usedPreKeys.get(identityKey, 5));
    }

    /**
     * This happens if the successor of the preKey with the highest id could not be stored.
     */
    @Test
    public void newPreKeyWithSameIdReplacesPreviousOne() {
        PreKeyRecord newPreKey = KEY_UTIL.generateOmemoPreKeys(5, 1).get(5);
        usedPreKeys.add(identityKey, preKey);
        usedPreKeys.add(identityKey, newPreKey);
        assertSame(newPreKey, usedPreKeys.get(identityKey, 5));
    }

    @Test
    public void preKeyBelongsToIdentityKey() {
        IdentityKey otherIdentityKey = KEY_UTIL.generateOmemoIdentityKeyPair().getPublicKey();
        usedPreKeys.add(identityKey, preKey);
        assertNull(usedPreKeys.get(otherIdentityKey, 5));

        usedPreKeys.add(otherIdentityKey, KEY_UTIL.generateOmemoPreKeys(6, 1).get(6));
        assertNull(usedPreKeys.get(identityKey, 5));
        assertNull(usedPreKeys.get(otherIdentityKey, 5));
    }

    @Test
    public void repetitionIsDetected() {
        byte[] ratchetKey = { 1, 2, 3 };
        OmemoDevice device = new OmemoDevice(JidTestUtil.BARE_JID_1, 1);
        OmemoDevice sameJid = new OmemoDevice(JidTestUtil.BARE_JID_1, 2);
        OmemoDevice otherJid = new OmemoDevice(JidTestUtil.BARE_JID_2, 1);
        usedPreKeys.add(identityKey, preKey);
        assertFalse(usedPreKeys.isRepetition(5, ratchetKey, device, false));

        usedPreKeys.addSession(5, ratchetKey, device, false);
        assertTrue(usedPreKeys.isRepetition(5, ratchetKey.clone(), device, true));
        assertTrue(usedPreKeys.isRepetition(5, ratchetKey, sameJid, true));
        assertTrue(usedPreKeys.isRepetition(5, ratchetKey, otherJid, false));
        assertFalse(usedPreKeys.isRepetition(5, ratchetKey, otherJid, true));
        assertFalse(usedPreKeys.isRepetition(5, new byte[] { 1, 2, 4 }, device, false));
        assertFalse(usedPreKeys.isRepetition(6, ratchetKey, device, false));

        usedPreKeys.addSession(5, ratchetKey, otherJid, true);
        assertTrue(usedPreKeys.isRepetition(5, ratchetKey, new OmemoDevice(JidTestUtil.DOMAIN_BARE_JID_1, 1), true));
        assertTrue(usedPreKeys.isRepetition(5, ratchetKey, device, true));
        assertTrue(usedPreKeys.isRepetition(5, ratchetKey, otherJid, true));
    }
}
