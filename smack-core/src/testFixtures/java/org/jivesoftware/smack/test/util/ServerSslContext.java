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
package org.jivesoftware.smack.test.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/**
 * Creates the SSL context of test servers.
 */
public final class ServerSslContext {

    private ServerSslContext() {
    }

    /**
     * Create the SSL context of a test server, with a self-signed certificate which is created by the keytool of the
     * JDK that runs the test. The test is skipped if there is no keytool.
     *
     * @return the SSL context.
     * @throws IOException if the certificate could not be created or read.
     * @throws GeneralSecurityException if the certificate can not be used.
     * @throws InterruptedException if the thread was interrupted.
     */
    public static SSLContext create() throws IOException, GeneralSecurityException, InterruptedException {
        return create("EC", "SHA256withECDSA");
    }

    /**
     * Create the SSL context of a test server, like {@link #create()}, but with a certificate that uses the given
     * algorithms.
     *
     * @param keyAlgorithm the algorithm of the key, for example 'EC'.
     * @param signatureAlgorithm the signature algorithm of the certificate, for example 'SHA256withECDSA'.
     * @return the SSL context.
     * @throws IOException if the certificate could not be created or read.
     * @throws GeneralSecurityException if the certificate can not be used.
     * @throws InterruptedException if the thread was interrupted.
     */
    public static SSLContext create(String keyAlgorithm, String signatureAlgorithm)
                    throws IOException, GeneralSecurityException, InterruptedException {
        final Path keytool = Paths.get(System.getProperty("java.home"), "bin", "keytool");
        assumeTrue(Files.isExecutable(keytool), "The keytool of the JDK is required to create a certificate");

        final String password = "password";
        final Path directory = Files.createTempDirectory("smack-test");
        final Path keyStoreFile = directory.resolve("keystore.p12");
        try {
            Process process = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "server", "-keyalg",
                            keyAlgorithm, "-sigalg", signatureAlgorithm, "-dname", "CN=example.org", "-validity", "2",
                            "-storetype", "PKCS12", "-keystore", keyStoreFile.toString(), "-storepass", password,
                            "-keypass", password)
                            .redirectErrorStream(true)
                            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                            .start();
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), "keytool did not terminate");
            assertEquals(0, process.exitValue(), "keytool failed");

            KeyStore keyStore = KeyStore.getInstance("PKCS12");
            try (InputStream inputStream = Files.newInputStream(keyStoreFile)) {
                keyStore.load(inputStream, password.toCharArray());
            }
            KeyManagerFactory keyManagerFactory = KeyManagerFactory.getInstance(
                            KeyManagerFactory.getDefaultAlgorithm());
            keyManagerFactory.init(keyStore, password.toCharArray());
            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(keyManagerFactory.getKeyManagers(), null, null);
            return sslContext;
        } finally {
            Files.deleteIfExists(keyStoreFile);
            Files.deleteIfExists(directory);
        }
    }
}
