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

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;

/**
 * Writes files so that they are never seen partly written, and that only their owner can read them.
 */
public final class AtomicFileWriter {

    @FunctionalInterface
    public interface ContentWriter {
        void writeTo(OutputStream outputStream) throws IOException;
    }

    private AtomicFileWriter() {
    }

    /**
     * Write a file by writing a temporary file in the same directory, which then replaces the target. If this fails,
     * then the target is left as it was. Missing directories are created. If the file system knows POSIX permissions,
     * then the file, and the directories created by this method, can only be accessed by their owner.
     * <p>
     * If the target is a symbolic link, then the link is replaced, and not the file it refers to. But the directory of the
     * target may be a symbolic link.
     * </p>
     * <p>
     * The interrupted status of the thread has no influence on this method, and is not changed by it.
     * </p>
     *
     * @param target the file to write.
     * @param writer writes the content of the file, and may close the stream it gets.
     * @throws IOException if an I/O error occurred.
     */
    public static void writeAtomically(File target, ContentWriter writer) throws IOException {
        Path targetPath = target.getAbsoluteFile().toPath();
        Path directory = targetPath.getParent();
        if (directory == null) {
            throw new IOException("Not a file: " + target);
        }

        createDirectories(directory.toFile());

        // On file systems with POSIX permissions, the created file is only accessible by its owner.
        Path temporaryFile = Files.createTempFile(directory, "smack", ".tmp");
        try {
            // Do not use Files.newOutputStream(), nor FileChannel, as both fail if the thread is interrupted.
            File file = temporaryFile.toFile();
            try (OutputStream outputStream = new BufferedOutputStream(new FileOutputStream(file))) {
                writer.writeTo(outputStream);
            }

            // Ensure that the content has reached the storage before the file gets its final name, as otherwise a crash
            // of the system could leave an empty file. Open the file again for this, as the writer may have closed it.
            try (FileOutputStream outputStream = new FileOutputStream(file, true)) {
                outputStream.getFD().sync();
            }

            try {
                Files.move(temporaryFile, targetPath, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporaryFile, targetPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporaryFile);
        }
    }

    /**
     * Create a directory, including its missing parents, unless it already exists. If the file system knows POSIX
     * permissions, then the created directories can only be accessed by their owner.
     *
     * @param directory the directory to create.
     * @throws IOException if an I/O error occurred.
     */
    public static void createDirectories(File directory) throws IOException {
        Path path = directory.getAbsoluteFile().toPath();
        // Files.createDirectories() fails on some Java versions if the path is a symbolic link to a directory.
        if (Files.isDirectory(path)) {
            return;
        }

        if (path.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.createDirectories(path,
                            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        } else {
            Files.createDirectories(path);
        }
    }
}
