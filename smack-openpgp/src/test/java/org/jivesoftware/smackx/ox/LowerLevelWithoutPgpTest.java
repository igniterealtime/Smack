/*
 *
 * Copyright 2026 Florian Schmaus.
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
package org.jivesoftware.smackx.ox;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.time.Instant;
import java.util.Collections;

import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.util.stringencoder.Base64;

import org.jivesoftware.smackx.ox.crypto.OpenPgpProvider;
import org.jivesoftware.smackx.ox.crypto.PainlessOpenPgpProvider;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.element.SigncryptElement;
import org.jivesoftware.smackx.ox.exception.OpenPgpException;

import org.junit.jupiter.api.Test;
import org.jxmpp.jid.EntityBareJid;
import org.jxmpp.jid.impl.JidCreate;

/**
 * Ensures that an application which only uses {@link OpenPgpContentProcessor} and {@link OpenPgpKeyNodes} needs neither
 * PGPainless nor Bouncy Castle.
 */
public class LowerLevelWithoutPgpTest {

    @Test
    public void lowerLevelWorksWithoutPgpTest() throws ReflectiveOperationException {
        Thread thread = Thread.currentThread();
        ClassLoader previousClassLoader = thread.getContextClassLoader();
        ClassLoader classLoader = new ClassLoaderWithoutPgp(LowerLevelWithoutPgpTest.class.getClassLoader());
        thread.setContextClassLoader(classLoader);
        try {
            Class<?> application = classLoader.loadClass(Application.class.getName());
            assertNotSame(Application.class, application);
            application.getMethod("run").invoke(null);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof Error) {
                throw (Error) e.getCause();
            }
            throw e;
        } finally {
            thread.setContextClassLoader(previousClassLoader);
        }
    }

    /**
     * Is loaded by a {@link ClassLoaderWithoutPgp}, together with an own copy of Smack.
     */
    public static final class Application {

        private static final EntityBareJid ALICE = JidCreate.entityBareFromOrThrowUnchecked("alice@example.org");
        private static final OpenPgpV4Fingerprint FINGERPRINT = OpenPgpV4Fingerprint.from("0123456789ABCDEF0123456789ABCDEF01234567");

        private Application() {
        }

        /**
         * Use the whole lower level.
         *
         * @throws SmackException if the test fails.
         * @throws XMPPException if the test fails.
         * @throws InterruptedException if the test fails.
         * @throws IOException if the test fails.
         * @throws OpenPgpException if the test fails.
         * @throws OpenPgpMessageRejectedException if the test fails.
         */
        public static void run() throws SmackException, XMPPException, InterruptedException, IOException, OpenPgpException,
                        OpenPgpMessageRejectedException {
            // Ensure that the test tests something.
            assertThrows(ClassNotFoundException.class, () -> Class.forName("org.pgpainless.PGPainless"));
            assertThrows(ClassNotFoundException.class, () -> Class.forName("org.bouncycastle.openpgp.PGPException"));
            assertThrows(NoClassDefFoundError.class, () -> new PainlessOpenPgpProvider(null).getStore());

            Base64.setEncoder(new JavaUtilEncoder());
            // This also runs the initializers of Smack, among them the OpenPgpInitializer.
            PepTestConnection connection = new PepTestConnection();
            EntityBareJid ownJid = connection.getUser().asEntityBareJid();
            OpenPgpProvider provider = new ProviderWithoutCryptography();

            OpenPgpContentProcessor processor = new OpenPgpContentProcessor(provider);
            SigncryptElement content = new SigncryptElement(Collections.singleton(ownJid),
                            Collections.singletonList(new Message.Body(null, "Hello")));
            OpenPgpElement encrypted = processor.signAndEncrypt(content, ALICE, Collections.singleton(ownJid), null);
            OpenPgpDecryptionRequest request = new OpenPgpDecryptionRequest(connection, null, encrypted, ALICE, ownJid, null);
            OpenedContent<SigncryptElement> opened = processor.openSigncrypt(request);
            assertArrayEquals(content.toBytes(), opened.getOpenPgpMessage().getContentBytes());
            assertSame(SigncryptElement.class, processor.open(request).getElement().getClass());
            OpenPgpDecryptionRequest otherRequest = new OpenPgpDecryptionRequest(connection, null, encrypted, ownJid, ALICE, null);
            assertThrows(OpenPgpMessageRejectedException.class, () -> processor.openSigncrypt(otherRequest));

            OpenPgpKeyNodes keyNodes = new OpenPgpKeyNodes(connection);
            byte[] key = { 1, 2, 3 };
            assertTrue(keyNodes.announce(provider, FINGERPRINT, key));
            assertFalse(keyNodes.announce(provider, FINGERPRINT, key));
            assertEquals(Collections.singleton(FINGERPRINT), keyNodes.fetchKeyList(ALICE).getMetadata().keySet());
            assertArrayEquals(key, keyNodes.fetchKey(ALICE, FINGERPRINT).getDataElement().getPubKeyBytes());
            assertTrue(keyNodes.withdraw(FINGERPRINT));
        }
    }

    private static final class ProviderWithoutCryptography implements OpenPgpProvider {
        @Override
        public OpenPgpMessage decryptAndOrVerify(OpenPgpDecryptionRequest request) throws OpenPgpException {
            return new OpenPgpMessage(request.getElement().getOpenPgpMessageBytes(), OpenPgpMessage.State.signcrypt,
                            Collections.singletonList(new OpenPgpSignatureInfo(Application.FINGERPRINT, null, Instant.now())));
        }

        @Override
        public byte[] signAndEncrypt(OpenPgpEncryptionRequest request) {
            return request.getContent();
        }
    }

    private static final class JavaUtilEncoder implements Base64.Encoder {
        @Override
        public byte[] decode(String string) {
            return java.util.Base64.getDecoder().decode(string);
        }

        @Override
        public String encodeToString(byte[] input) {
            return java.util.Base64.getEncoder().encodeToString(input);
        }

        @Override
        public String encodeToStringWithoutPadding(byte[] input) {
            return java.util.Base64.getEncoder().withoutPadding().encodeToString(input);
        }

        @Override
        public byte[] encode(byte[] input) {
            return java.util.Base64.getEncoder().encode(input);
        }
    }

    /**
     * Loads Smack again, but finds neither PGPainless nor Bouncy Castle.
     */
    private static final class ClassLoaderWithoutPgp extends ClassLoader {

        private ClassLoaderWithoutPgp(ClassLoader parent) {
            super(parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.startsWith("org.bouncycastle.") || name.startsWith("org.pgpainless.")) {
                throw new ClassNotFoundException(name);
            }
            if (!name.startsWith("org.jivesoftware.")) {
                return super.loadClass(name, resolve);
            }
            synchronized (getClassLoadingLock(name)) {
                Class<?> loadedClass = findLoadedClass(name);
                return loadedClass != null ? loadedClass : define(name);
            }
        }

        private Class<?> define(String name) throws ClassNotFoundException {
            URL resource = getParent().getResource(name.replace('.', '/') + ".class");
            if (resource == null) {
                throw new ClassNotFoundException(name);
            }
            try (InputStream inputStream = resource.openStream()) {
                byte[] bytes = inputStream.readAllBytes();
                return defineClass(name, bytes, 0, bytes.length);
            } catch (IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }
}
