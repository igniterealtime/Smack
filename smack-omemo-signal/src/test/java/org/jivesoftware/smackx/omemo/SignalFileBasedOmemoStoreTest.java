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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.jivesoftware.smackx.omemo.exceptions.CorruptedOmemoKeyException;
import org.jivesoftware.smackx.omemo.internal.OmemoCachedDeviceList;
import org.jivesoftware.smackx.omemo.internal.OmemoDevice;
import org.jivesoftware.smackx.omemo.signal.SignalFileBasedOmemoStore;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jxmpp.jid.JidTestUtil;
import org.whispersystems.libsignal.IdentityKeyPair;
import org.whispersystems.libsignal.state.SessionRecord;

public class SignalFileBasedOmemoStoreTest {

    private static final OmemoDevice DEVICE = new OmemoDevice(JidTestUtil.BARE_JID_1, 1);
    private static final OmemoDevice CONTACTS_DEVICE = new OmemoDevice(JidTestUtil.BARE_JID_2, 2);

    @TempDir
    Path directory;

    @SuppressWarnings("JavaUtilDate")
    @Test
    public void truncatedDateIsIgnored() throws IOException {
        SignalFileBasedOmemoStore store = new SignalFileBasedOmemoStore(directory.toFile());
        store.setDateOfLastSignedPreKeyRenewal(DEVICE, new Date(1000));
        List<Path> files;
        try (Stream<Path> stream = Files.walk(directory)) {
            files = stream.filter(path -> Files.isRegularFile(path)).collect(Collectors.toList());
        }
        assertEquals(1, files.size());
        Files.write(files.get(0), new byte[3]);

        assertNull(store.getDateOfLastSignedPreKeyRenewal(DEVICE));
        store.setDateOfLastSignedPreKeyRenewal(DEVICE, new Date(2000));
        assertEquals(2000, store.getDateOfLastSignedPreKeyRenewal(DEVICE).getTime());
    }

    @Test
    public void filesAreOnlyAccessibleByOwner() throws IOException {
        assumePosix();
        Path basePath = directory.resolve("base");
        SignalFileBasedOmemoStore store = new SignalFileBasedOmemoStore(basePath.toFile());

        store.storeOmemoIdentityKeyPair(DEVICE, store.generateOmemoIdentityKeyPair());
        store.storeOmemoPreKeys(DEVICE, store.generateOmemoPreKeys(1, 2));
        store.storeOmemoMessageCounter(DEVICE, CONTACTS_DEVICE, 1);

        List<Path> paths;
        try (Stream<Path> stream = Files.walk(basePath)) {
            paths = stream.collect(Collectors.toList());
        }
        assertEquals(4, paths.stream().filter(path -> Files.isRegularFile(path)).count());
        for (Path path : paths) {
            assertPermissions(Files.isDirectory(path) ? "rwx------" : "rw-------", path);
        }
    }

    @Test
    public void accessToExistingStoreIsRestricted() throws IOException {
        assumePosix();
        Path storeDirectory = Files.createDirectory(directory.resolve(FileBasedOmemoStore.FileHierarchy.STORE));
        Files.setPosixFilePermissions(storeDirectory, PosixFilePermissions.fromString("rwxr-xr-x"));
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwxr-xr-x"));

        new SignalFileBasedOmemoStore(directory.toFile());

        assertPermissions("rwx------", storeDirectory);
        // The base directory may be used by the application for other files too.
        assertPermissions("rwxr-xr-x", directory);
    }

    @Test
    public void existingFileIsReplaced() throws IOException {
        assumePosix();
        SignalFileBasedOmemoStore store = new SignalFileBasedOmemoStore(directory.toFile());
        store.storeOmemoIdentityKeyPair(DEVICE, store.generateOmemoIdentityKeyPair());
        Path file = new FileBasedOmemoStore.FileHierarchy(directory.toFile()).getIdentityKeyPairPath(DEVICE).toPath();
        byte[] oldContent = Files.readAllBytes(file);
        // If the file was overwritten in place, then the content would also change under its other name.
        Path oldFile = Files.createLink(directory.resolve("old"), file);

        IdentityKeyPair identityKeyPair = store.generateOmemoIdentityKeyPair();
        store.storeOmemoIdentityKeyPair(DEVICE, identityKeyPair);

        assertArrayEquals(identityKeyPair.serialize(), Files.readAllBytes(file));
        assertArrayEquals(oldContent, Files.readAllBytes(oldFile));
    }

    @Test
    public void leftOverTemporaryFilesAreIgnored() throws IOException, CorruptedOmemoKeyException {
        SignalFileBasedOmemoStore store = new SignalFileBasedOmemoStore(directory.toFile());
        store.storeOmemoPreKeys(DEVICE, store.generateOmemoPreKeys(1, 2));
        store.storeOmemoSignedPreKey(DEVICE, 1,
                        store.generateOmemoSignedPreKey(store.generateOmemoIdentityKeyPair(), 1));

        FileBasedOmemoStore.FileHierarchy hierarchy = new FileBasedOmemoStore.FileHierarchy(directory.toFile());
        Path preKeys = hierarchy.getPreKeysDirectory(DEVICE).toPath();
        Files.copy(preKeys.resolve("1"), preKeys.resolve("smack123.tmp"));
        Path signedPreKeys = hierarchy.getSignedPreKeysDirectory(DEVICE).toPath();
        Files.copy(signedPreKeys.resolve("1"), signedPreKeys.resolve("smack123.tmp"));

        assertEquals(2, store.loadOmemoPreKeys(DEVICE).size());
        assertEquals(1, store.loadOmemoSignedPreKeys(DEVICE).size());
    }

    /**
     * The directory of a contact contains a directory for each device, but also the files with the list of its devices.
     *
     * @throws IOException if an unexpected I/O error occurs.
     */
    @Test
    public void allSessionsOfContactAreRemoved() throws IOException {
        SignalFileBasedOmemoStore store = new SignalFileBasedOmemoStore(directory.toFile());
        OmemoDevice secondDevice = new OmemoDevice(CONTACTS_DEVICE.getJid(), 3);
        OmemoDevice deviceWithoutSession = new OmemoDevice(CONTACTS_DEVICE.getJid(), 4);
        OmemoDevice deviceOfOtherContact = new OmemoDevice(JidTestUtil.BARE_JID_1, 2);
        OmemoCachedDeviceList deviceList = new OmemoCachedDeviceList();
        deviceList.addDevice(CONTACTS_DEVICE.getDeviceId());
        store.storeCachedDeviceList(DEVICE, CONTACTS_DEVICE.getJid(), deviceList);
        store.storeOmemoMessageCounter(DEVICE, CONTACTS_DEVICE, 1);
        store.storeOmemoMessageCounter(DEVICE, deviceWithoutSession, 1);
        for (OmemoDevice device : Arrays.asList(CONTACTS_DEVICE, secondDevice, deviceOfOtherContact)) {
            store.storeRawSession(DEVICE, device, new SessionRecord());
        }

        store.removeAllRawSessionsOf(DEVICE, CONTACTS_DEVICE.getJid());

        assertFalse(store.containsRawSession(DEVICE, CONTACTS_DEVICE));
        assertFalse(store.containsRawSession(DEVICE, secondDevice));
        assertTrue(store.containsRawSession(DEVICE, deviceOfOtherContact));
        // Everything else is kept.
        assertEquals(deviceList.getActiveDevices(),
                        store.loadCachedDeviceList(DEVICE, CONTACTS_DEVICE.getJid()).getActiveDevices());
        assertEquals(1, store.loadOmemoMessageCounter(DEVICE, CONTACTS_DEVICE));
    }

    private void assumePosix() {
        assumeTrue(directory.getFileSystem().supportedFileAttributeViews().contains("posix"));
    }

    private static void assertPermissions(String expected, Path path) throws IOException {
        assertEquals(expected, PosixFilePermissions.toString(Files.getPosixFilePermissions(path)), path.toString());
    }
}
