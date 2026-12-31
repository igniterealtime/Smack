/*
 *
 * Copyright 2017 Paul Schaub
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

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.jivesoftware.smackx.omemo.OmemoConfiguration;
import org.jivesoftware.smackx.omemo.OmemoManager;
import org.jivesoftware.smackx.omemo.OmemoStore;
import org.jivesoftware.smackx.omemo.exceptions.CorruptedOmemoKeyException;
import org.jivesoftware.smackx.omemo.internal.OmemoDevice;

import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.impl.JidCreate;
import org.jxmpp.stringprep.XmppStringprepException;
import org.whispersystems.libsignal.IdentityKey;
import org.whispersystems.libsignal.IdentityKeyPair;
import org.whispersystems.libsignal.InvalidKeyIdException;
import org.whispersystems.libsignal.SessionCipher;
import org.whispersystems.libsignal.SignalProtocolAddress;
import org.whispersystems.libsignal.ecc.ECPublicKey;
import org.whispersystems.libsignal.state.IdentityKeyStore;
import org.whispersystems.libsignal.state.PreKeyBundle;
import org.whispersystems.libsignal.state.PreKeyRecord;
import org.whispersystems.libsignal.state.PreKeyStore;
import org.whispersystems.libsignal.state.SessionRecord;
import org.whispersystems.libsignal.state.SessionState;
import org.whispersystems.libsignal.state.SessionStore;
import org.whispersystems.libsignal.state.SignedPreKeyRecord;
import org.whispersystems.libsignal.state.SignedPreKeyStore;

/**
 * Class that adapts libsignal-protocol-java's Store classes to the OmemoStore class.
 *
 * @author Paul Schaub
 */
public class SignalOmemoStoreConnector
        implements IdentityKeyStore, SessionStore, PreKeyStore, SignedPreKeyStore {

    private static final Logger LOGGER = Logger.getLogger(SignalOmemoStoreConnector.class.getName());

    private final OmemoStore<IdentityKeyPair, IdentityKey, PreKeyRecord, SignedPreKeyRecord, SessionRecord,
            SignalProtocolAddress, ECPublicKey, PreKeyBundle, SessionCipher>
            omemoStore;
    private final OmemoManager omemoManager;
    private final UsedPreKeys usedPreKeys = new UsedPreKeys(System::currentTimeMillis);

    /**
     * The base keys of the sessions that must not be used to send something. A device can have several sessions, and
     * libsignal makes an old one the current one if a message is received for it. So the device is not sufficient.
     */
    private final Map<OmemoDevice, Set<ByteBuffer>> sessionsToReplace = new HashMap<>();
    private boolean decryptingArchive;

    public SignalOmemoStoreConnector(OmemoManager omemoManager, OmemoStore<IdentityKeyPair,
            IdentityKey, PreKeyRecord, SignedPreKeyRecord, SessionRecord, SignalProtocolAddress, ECPublicKey,
            PreKeyBundle, SessionCipher> store) {
        this.omemoManager = omemoManager;
        this.omemoStore = store;
    }

    OmemoDevice getOurDevice() {
        return omemoManager.getOwnDevice();
    }

    @Override
    public IdentityKeyPair getIdentityKeyPair() {
        try {
            return omemoStore.loadOmemoIdentityKeyPair(getOurDevice());
        } catch (CorruptedOmemoKeyException | IOException e) {
            LOGGER.log(Level.SEVERE, "IdentityKeyPair seems to be invalid.", e);
            return null;
        }
    }

    /**
     * The OMEMO protocol does not make use of a local registration ID, so we can simply return 0 here.
     *
     * @return local registration id.
     */
    @Override
    public int getLocalRegistrationId() {
        return 0;
    }

    @Override
    public boolean saveIdentity(SignalProtocolAddress signalProtocolAddress, IdentityKey identityKey) {
        OmemoDevice device;
        try {
            device = asOmemoDevice(signalProtocolAddress);
        } catch (XmppStringprepException e) {
            throw new AssertionError(e);
        }

        try {
            omemoStore.storeOmemoIdentityKey(getOurDevice(), device, identityKey);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return true;
    }

    @Override
    public boolean isTrustedIdentity(SignalProtocolAddress signalProtocolAddress,
                                     IdentityKey identityKey,
                                     Direction direction) {
        // Disable internal trust management. Instead we use OmemoStore.isTrustedOmemoIdentity() before encrypting
        // for a recipient.
        return true;
    }

    @Override
    public IdentityKey getIdentity(SignalProtocolAddress address) {
        OmemoDevice device;
        try {
            device = asOmemoDevice(address);
        } catch (XmppStringprepException e) {
            throw new AssertionError(e);
        }

        try {
            return omemoStore.loadOmemoIdentityKey(getOurDevice(), device);
        } catch (IOException | CorruptedOmemoKeyException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public PreKeyRecord loadPreKey(int i) throws InvalidKeyIdException {
        PreKeyRecord preKey;
        try {
            preKey = omemoStore.loadOmemoPreKey(getOurDevice(), i);
            if (preKey == null) {
                preKey = usedPreKeys.get(getIdentityKeyPair().getPublicKey(), i);
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }

        if (preKey == null) {
            throw new InvalidKeyIdException("No PreKey with Id " + i + " found.");
        }

        return preKey;
    }

    @Override
    public void storePreKey(int i, PreKeyRecord preKeyRecord) {
        try {
            omemoStore.storeOmemoPreKey(getOurDevice(), i, preKeyRecord);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public boolean containsPreKey(int i) {
        try {
            return loadPreKey(i) != null;
        } catch (InvalidKeyIdException e) {
            return false;
        }
    }

    @Override
    public void removePreKey(int i) {
        OmemoDevice ourDevice = getOurDevice();
        try {
            PreKeyRecord preKey = omemoStore.loadOmemoPreKey(ourDevice, i);
            if (preKey == null) {
                // It was used and removed before.
                return;
            }
            if (OmemoConfiguration.getKeepUsedPreKeysForHours() > 0) {
                usedPreKeys.add(getIdentityKeyPair().getPublicKey(), preKey);
            }

            // New preKeys are numbered after the highest existing one. So that one needs a successor before it is removed,
            // as its id would be used again otherwise.
            TreeMap<Integer, PreKeyRecord> preKeys = omemoStore.loadOmemoPreKeys(ourDevice);
            if (!preKeys.isEmpty() && preKeys.lastKey() == i) {
                omemoStore.storeOmemoPreKeys(ourDevice, omemoStore.generateOmemoPreKeys(i + 1, 1));
            }
        } catch (IOException e) {
            LOGGER.log(Level.SEVERE, "Could not store a new preKey", e);
        }
        omemoStore.removeOmemoPreKey(ourDevice, i);
    }

    UsedPreKeys getUsedPreKeys() {
        return usedPreKeys;
    }

    void setDecryptingArchive(boolean decryptingArchive) {
        this.decryptingArchive = decryptingArchive;
    }

    /**
     * Has to be called after a message established a new session.
     *
     * @param preKeyId the id of our preKey.
     * @param ratchetKey the ratchet key of the message.
     * @param session the new session.
     * @param senderKnown <code>true</code> if we knew the identity key of the device before.
     */
    void onSessionEstablished(int preKeyId, byte[] ratchetKey, UsedPreKeys.Session session, boolean senderKnown) {
        usedPreKeys.addSession(preKeyId, ratchetKey, session, senderKnown).forEach(this::replaceSession);
        if (decryptingArchive && usedPreKeys.contains(preKeyId)) {
            replaceSession(session);
        }
    }

    /**
     * Replace a session before it is used to send something.
     *
     * @param session the session.
     */
    private void replaceSession(UsedPreKeys.Session session) {
        SessionRecord record = loadSession(asAddress(session.device));
        Set<ByteBuffer> existingSessions = new HashSet<>();
        existingSessions.add(ByteBuffer.wrap(record.getSessionState().getAliceBaseKey()));
        for (SessionState state : record.getPreviousSessionStates()) {
            existingSessions.add(ByteBuffer.wrap(state.getAliceBaseKey()));
        }

        Set<ByteBuffer> sessions = sessionsToReplace.computeIfAbsent(session.device, key -> new HashSet<>());
        sessions.add(session.baseKey);
        // libsignal limits the number of sessions, so this also limits the number of base keys.
        sessions.retainAll(existingSessions);
    }

    boolean isSessionToBeReplaced(OmemoDevice device) {
        Set<ByteBuffer> sessions = sessionsToReplace.get(device);
        return sessions != null
                && sessions.contains(ByteBuffer.wrap(loadSession(asAddress(device)).getSessionState().getAliceBaseKey()));
    }

    @Override
    public SessionRecord loadSession(SignalProtocolAddress signalProtocolAddress) {
        OmemoDevice device;
        try {
            device = asOmemoDevice(signalProtocolAddress);
        } catch (XmppStringprepException e) {
            throw new AssertionError(e);
        }

        try {
            SessionRecord record = omemoStore.loadRawSession(getOurDevice(), device);
            if (record == null) {
                return new SessionRecord();
            }
            // libsignal modifies the record before it knows if the message is authentic, and requires a copy therefore.
            return new SessionRecord(record.serialize());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public List<Integer> getSubDeviceSessions(String s) {
        BareJid jid;
        try {
            jid = JidCreate.bareFrom(s);
        } catch (XmppStringprepException e) {
            throw new AssertionError(e);
        }

        try {
            return new ArrayList<>(omemoStore.loadAllRawSessionsOf(getOurDevice(), jid).keySet());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void storeSession(SignalProtocolAddress signalProtocolAddress, SessionRecord sessionRecord) {
        OmemoDevice device;
        try {
            device = asOmemoDevice(signalProtocolAddress);
        } catch (XmppStringprepException e) {
            throw new AssertionError(e);
        }

        try {
            omemoStore.storeRawSession(getOurDevice(), device, sessionRecord);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public boolean containsSession(SignalProtocolAddress signalProtocolAddress) {
        OmemoDevice device;
        try {
            device = asOmemoDevice(signalProtocolAddress);
        } catch (XmppStringprepException e) {
            throw new AssertionError(e);
        }

        return omemoStore.containsRawSession(getOurDevice(), device);
    }

    @Override
    public void deleteSession(SignalProtocolAddress signalProtocolAddress) {
        OmemoDevice device;
        try {
            device = asOmemoDevice(signalProtocolAddress);
        } catch (XmppStringprepException e) {
            throw new AssertionError(e);
        }

        omemoStore.removeRawSession(getOurDevice(), device);
    }

    @Override
    public void deleteAllSessions(String s) {
        BareJid jid;
        try {
            jid = JidCreate.bareFrom(s);
        } catch (XmppStringprepException e) {
            throw new AssertionError(e);
        }

        omemoStore.removeAllRawSessionsOf(getOurDevice(), jid);
    }

    @Override
    public SignedPreKeyRecord loadSignedPreKey(int i) throws InvalidKeyIdException {
        SignedPreKeyRecord signedPreKeyRecord;
        try {
            signedPreKeyRecord = omemoStore.loadOmemoSignedPreKey(getOurDevice(), i);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        if (signedPreKeyRecord == null) {
            throw new InvalidKeyIdException("No signed preKey with id " + i + " found.");
        }
        return signedPreKeyRecord;
    }

    @Override
    public List<SignedPreKeyRecord> loadSignedPreKeys() {

        TreeMap<Integer, SignedPreKeyRecord> signedPreKeyRecordHashMap;
        try {
            signedPreKeyRecordHashMap = omemoStore.loadOmemoSignedPreKeys(getOurDevice());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return new ArrayList<>(signedPreKeyRecordHashMap.values());
    }

    @Override
    public void storeSignedPreKey(int i, SignedPreKeyRecord signedPreKeyRecord) {
        try {
            omemoStore.storeOmemoSignedPreKey(getOurDevice(), i, signedPreKeyRecord);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public boolean containsSignedPreKey(int i) {
        try {
            return loadSignedPreKey(i) != null;
        } catch (InvalidKeyIdException e) {
            LOGGER.log(Level.WARNING, "containsSignedPreKey has failed: " + e.getMessage());
            return false;
        }
    }

    @Override
    public void removeSignedPreKey(int i) {
        omemoStore.removeOmemoSignedPreKey(getOurDevice(), i);
    }

    private static OmemoDevice asOmemoDevice(SignalProtocolAddress address) throws XmppStringprepException {
        return new OmemoDevice(JidCreate.bareFrom(address.getName()), address.getDeviceId());
    }

    public static SignalProtocolAddress asAddress(OmemoDevice device) {
        return new SignalProtocolAddress(device.getJid().toString(), device.getDeviceId());
    }
}
