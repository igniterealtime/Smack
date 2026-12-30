/*
 *
 * Copyright 2026 Florian Schmaus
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
package org.jivesoftware.smack.internal;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class AtomicFileWriterTest {

    private static final byte[] OLD = "The old and longer content".getBytes(StandardCharsets.UTF_8);
    private static final byte[] NEW = "The new content".getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path directory;

    @Test
    public void writesNewFileInMissingDirectories() throws IOException {
        Path target = directory.resolve("a").resolve("b").resolve("file");

        AtomicFileWriter.writeAtomically(target.toFile(), out -> out.write(NEW));

        assertArrayEquals(NEW, Files.readAllBytes(target));
        assertOnlyFileInDirectory(target);
    }

    @Test
    public void replacesExistingFile() throws IOException {
        Path target = Files.write(directory.resolve("file"), OLD);

        AtomicFileWriter.writeAtomically(target.toFile(), out -> out.write(NEW));

        assertArrayEquals(NEW, Files.readAllBytes(target));
        assertOnlyFileInDirectory(target);
    }

    @Test
    public void writerMayCloseTheStream() throws IOException {
        Path target = directory.resolve("file");

        AtomicFileWriter.writeAtomically(target.toFile(), out -> {
            try (OutputStream closedByWriter = out) {
                closedByWriter.write(NEW);
            }
        });

        assertArrayEquals(NEW, Files.readAllBytes(target));
    }

    /**
     * The interrupt is meant for whatever the thread does next, but it must not prevent that the state is stored.
     *
     * @throws IOException if an unexpected I/O error occurs.
     */
    @Test
    public void interruptedThreadCanWrite() throws IOException {
        Path target = Files.write(directory.resolve("file"), OLD);

        Thread.currentThread().interrupt();
        try {
            AtomicFileWriter.writeAtomically(target.toFile(), out -> out.write(NEW));
        } finally {
            // Also resets the flag, as it must not affect other tests.
            assertTrue(Thread.interrupted());
        }

        assertArrayEquals(NEW, Files.readAllBytes(target));
        assertOnlyFileInDirectory(target);
    }

    @Test
    public void oldContentIsKeptIfWritingFails() throws IOException {
        Path target = Files.write(directory.resolve("file"), OLD);

        assertThrows(IOException.class, () -> AtomicFileWriter.writeAtomically(target.toFile(), out -> {
            out.write(NEW);
            throw new IOException("Test");
        }));
        assertThrows(IllegalStateException.class, () -> AtomicFileWriter.writeAtomically(target.toFile(), out -> {
            out.write(NEW);
            throw new IllegalStateException("Test");
        }));

        assertArrayEquals(OLD, Files.readAllBytes(target));
        assertOnlyFileInDirectory(target);
    }

    @Test
    public void temporaryFileIsDeletedIfTargetIsDirectory() throws IOException {
        Path target = Files.createDirectory(directory.resolve("file"));

        assertThrows(IOException.class,
                        () -> AtomicFileWriter.writeAtomically(target.toFile(), out -> out.write(NEW)));

        assertTrue(Files.isDirectory(target));
        assertOnlyFileInDirectory(target);
    }

    @Test
    public void filesAndCreatedDirectoriesAreOnlyAccessibleByOwner() throws IOException {
        assumePosix();
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwxr-xr-x"));
        Path target = directory.resolve("a").resolve("b").resolve("file");

        AtomicFileWriter.writeAtomically(target.toFile(), out -> out.write(NEW));

        assertPermissions("rw-------", target);
        assertPermissions("rwx------", directory.resolve("a").resolve("b"));
        assertPermissions("rwx------", directory.resolve("a"));
        // The permissions of directories which already existed are not touched.
        assertPermissions("rwxr-xr-x", directory);
    }

    @Test
    public void permissionsOfExistingFileAreTightened() throws IOException {
        assumePosix();
        Path target = Files.write(directory.resolve("file"), OLD);
        Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rw-r--r--"));

        AtomicFileWriter.writeAtomically(target.toFile(), out -> out.write(NEW));

        assertPermissions("rw-------", target);
    }

    @Test
    public void directoryMayBeSymbolicLink() throws IOException {
        assumePosix();
        Path real = Files.createDirectory(directory.resolve("real"));
        Path link = Files.createSymbolicLink(directory.resolve("link"), real);

        AtomicFileWriter.writeAtomically(link.resolve("file").toFile(), out -> out.write(NEW));

        assertArrayEquals(NEW, Files.readAllBytes(real.resolve("file")));
    }

    private void assumePosix() {
        assumeTrue(directory.getFileSystem().supportedFileAttributeViews().contains("posix"));
    }

    private static void assertPermissions(String expected, Path path) throws IOException {
        assertEquals(expected, PosixFilePermissions.toString(Files.getPosixFilePermissions(path)));
    }

    private static void assertOnlyFileInDirectory(Path file) {
        assertArrayEquals(new File[] { file.toFile() }, file.getParent().toFile().listFiles());
    }
}
