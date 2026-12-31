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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;

import org.jivesoftware.smack.packet.ExtensionElement;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.provider.ExtensionElementProvider;
import org.jivesoftware.smack.provider.ProviderManager;
import org.jivesoftware.smack.test.util.LogRecordCounter;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.xml.XmlPullParser;

import org.jivesoftware.smackx.ox.OpenPgpMessage.State;
import org.jivesoftware.smackx.ox.OpenPgpMessageRejectedException.Reason;
import org.jivesoftware.smackx.ox.crypto.OpenPgpProvider;
import org.jivesoftware.smackx.ox.element.CryptElement;
import org.jivesoftware.smackx.ox.element.OpenPgpContentElement;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.element.SignElement;
import org.jivesoftware.smackx.ox.element.SigncryptElement;
import org.jivesoftware.smackx.ox.exception.OpenPgpException;
import org.jivesoftware.smackx.ox.provider.OpenPgpContentElementProvider;

import org.junit.jupiter.api.Test;
import org.jxmpp.JxmppContext;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.EntityBareJid;
import org.jxmpp.jid.Jid;
import org.jxmpp.jid.impl.JidCreate;

/**
 * Tests {@link OpenPgpContentProcessor} with a provider that does no cryptography.
 */
public class OpenPgpContentProcessorTest extends SmackTestSuite {

    private static final EntityBareJid ALICE = JidCreate.entityBareFromOrThrowUnchecked("alice@example.org");
    private static final EntityBareJid BOB = JidCreate.entityBareFromOrThrowUnchecked("bob@example.org");
    private static final EntityBareJid CAROL = JidCreate.entityBareFromOrThrowUnchecked("carol@example.org");
    private static final OpenPgpElement ELEMENT = new OpenPgpElement("AAAA");
    private static final OpenPgpSignatureInfo SIGNATURE = new OpenPgpSignatureInfo(
                    OpenPgpV4Fingerprint.from("0123456789ABCDEF0123456789ABCDEF01234567"), null,
                    Instant.ofEpochSecond(1767225600));

    private static final String SECRET = "secret";

    private final TestProvider provider = new TestProvider();
    private final OpenPgpContentProcessor processor = new OpenPgpContentProcessor(provider);

    @Test
    public void openTest() throws OpenPgpMessageRejectedException {
        OpenPgpMessage signcrypted = message(State.signcrypt, content("signcrypt", BOB), true);
        provider.decryption = request -> signcrypted;
        OpenPgpDecryptionRequest request = request(BOB);

        OpenedContent<SigncryptElement> opened = processor.openSigncrypt(request);
        assertSame(signcrypted, opened.getOpenPgpMessage());
        assertEquals(SECRET, getBody(opened.getElement()));
        assertSame(request, provider.decryptionRequest);
        assertInstanceOf(SigncryptElement.class, processor.open(request).getElement());

        provider.decryption = r -> message(State.sign, content("sign", BOB), true);
        assertInstanceOf(SignElement.class, processor.open(request).getElement());

        // Nobody has signed the recipients of this one.
        provider.decryption = r -> message(State.crypt, content("crypt", CAROL), false);
        assertInstanceOf(CryptElement.class, processor.open(request).getElement());
    }

    @Test
    public void decryptionFailedTest() {
        OpenPgpException exception = new OpenPgpException(SECRET);
        provider.decryption = request -> {
            throw exception;
        };
        assertIsRejected(Reason.DECRYPTION_FAILED, null, exception);
    }

    @Test
    public void providerErrorTest() {
        IllegalStateException exception = new IllegalStateException(SECRET);
        provider.decryption = request -> {
            throw exception;
        };
        assertIsRejected(Reason.PROVIDER_ERROR, null, exception);

        provider.decryption = request -> null;
        assertIsRejected(Reason.PROVIDER_ERROR, null, null);
    }

    /**
     * Everybody can write the content of a message that is only encrypted, hence it must not even be parsed.
     */
    @Test
    public void notSigncryptTest() {
        for (State state : Arrays.asList(State.sign, State.crypt)) {
            for (String content : Arrays.asList(content("signcrypt", BOB), content(state.name(), BOB), "Not XML")) {
                OpenPgpMessage message = message(state, content, state == State.sign);
                provider.decryption = request -> message;
                assertNothingIsParsed(() -> assertIsRejected(Reason.NOT_SIGNCRYPT, message, null,
                                () -> processor.openSigncrypt(request(BOB))));
            }
        }
    }

    @Test
    public void notSignedBySenderTest() {
        for (State state : Arrays.asList(State.signcrypt, State.sign)) {
            for (String content : Arrays.asList(content(state.name(), BOB), "Not XML")) {
                OpenPgpMessage message = message(state, content, false);
                provider.decryption = request -> message;
                assertNothingIsParsed(() -> assertIsRejected(Reason.NOT_SIGNED_BY_SENDER, message, null,
                                () -> processor.open(request(BOB))));
            }
        }
    }

    @Test
    public void invalidContentTest() {
        String valid = content("signcrypt", BOB);
        String[] contents = {
            "Not XML",
            valid + valid,
            valid + "<!-- foo",
            valid.replace("<payload>", "<payload/><payload>"),
            valid.replace("signcrypt", "message"),
        };
        for (String content : contents) {
            assertContentIsRejected(Reason.INVALID_CONTENT, content.getBytes(StandardCharsets.UTF_8));
        }

        byte[] malformedUtf8 = valid.getBytes(StandardCharsets.UTF_8);
        malformedUtf8[valid.indexOf(SECRET)] = (byte) 0xff;
        assertContentIsRejected(Reason.INVALID_CONTENT, malformedUtf8);
    }

    @Test
    public void contentDoesNotMatchStateTest() {
        for (String element : Arrays.asList("sign", "crypt")) {
            assertContentIsRejected(Reason.CONTENT_DOES_NOT_MATCH_STATE,
                            content(element, BOB).getBytes(StandardCharsets.UTF_8));
        }

        // The message claims to be signed, but it is not.
        OpenPgpMessage message = message(State.crypt, content("sign", BOB), false);
        provider.decryption = request -> message;
        OpenPgpMessageRejectedException exception = assertThrows(OpenPgpMessageRejectedException.class,
                        () -> processor.open(request(BOB)));
        assertEquals(Reason.CONTENT_DOES_NOT_MATCH_STATE, exception.getReason());
    }

    @Test
    public void notAddressedToUsTest() throws OpenPgpMessageRejectedException {
        OpenPgpMessage forCarol = message(State.signcrypt, content("signcrypt", CAROL), true);
        provider.decryption = request -> forCarol;
        // The recipient of the stanza is not protected.
        for (Jid outerTo : new Jid[] { BOB, CAROL, null }) {
            assertIsRejected(Reason.NOT_ADDRESSED_TO_US, forCarol, null,
                            () -> processor.openSigncrypt(request(outerTo)));
        }
        assertIsRejected(Reason.NOT_ADDRESSED_TO_US, forCarol, null,
                        () -> processor.openSigncrypt(requestWithoutStanza(null)));

        OpenPgpMessage forUs = message(State.signcrypt, content("signcrypt", BOB), true);
        provider.decryption = request -> forUs;
        assertNotNull(processor.openSigncrypt(request(JidCreate.fullFromOrThrowUnchecked(BOB + "/resource"))));
        assertNotNull(processor.openSigncrypt(request(null)));
        assertNotNull(processor.openSigncrypt(requestWithoutStanza(null)));
        assertIsRejected(Reason.NOT_ADDRESSED_TO_US, forUs, null, () -> processor.openSigncrypt(request(CAROL)));

        // Without encryption, the recipients have to be checked, too.
        OpenPgpMessage signedForCarol = message(State.sign, content("sign", CAROL), true);
        provider.decryption = request -> signedForCarol;
        assertIsRejected(Reason.NOT_ADDRESSED_TO_US, signedForCarol, null, () -> processor.open(request(BOB)));
    }

    @Test
    public void contextOfConcurrentMessagesTest() throws InterruptedException, ExecutionException, TimeoutException {
        // Both messages are at the provider at the same time.
        CyclicBarrier barrier = new CyclicBarrier(2);
        provider.decryption = request -> {
            try {
                barrier.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException | BrokenBarrierException | TimeoutException e) {
                throw new AssertionError(e);
            }
            return (OpenPgpMessage) request.getContext();
        };
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            OpenPgpMessage first = message(State.signcrypt, content("signcrypt", BOB), true);
            OpenPgpMessage second = message(State.signcrypt, content("signcrypt", BOB), true);
            Future<OpenedContent<SigncryptElement>> firstContent = executor.submit(
                            () -> processor.openSigncrypt(requestWithoutStanza(first)));
            Future<OpenedContent<SigncryptElement>> secondContent = executor.submit(
                            () -> processor.openSigncrypt(requestWithoutStanza(second)));
            assertSame(first, firstContent.get(30, TimeUnit.SECONDS).getOpenPgpMessage());
            assertSame(second, secondContent.get(30, TimeUnit.SECONDS).getOpenPgpMessage());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void contextIsNotKeptTest() throws OpenPgpMessageRejectedException, OpenPgpException, InterruptedException {
        provider.keepRequests = false;
        provider.decryption = request -> message(State.signcrypt, content("signcrypt", BOB), true);
        Object context = new Object();
        WeakReference<Object> reference = new WeakReference<>(context);
        OpenedContent<SigncryptElement> opened = processor.openSigncrypt(requestWithoutStanza(context));
        OpenPgpElement encrypted = processor.signAndEncrypt(signcrypt(ALICE), BOB, Collections.singleton(ALICE), context);
        context = null;

        long start = System.nanoTime();
        while (reference.get() != null && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(30)) {
            System.gc();
            Thread.sleep(10);
        }
        assertNull(reference.get());
        assertNotNull(opened.getElement());
        assertNotNull(encrypted);
    }

    @Test
    public void signAndEncryptTest() throws OpenPgpException {
        SigncryptElement element = signcrypt(ALICE, BOB);
        Object context = new Object();
        Set<BareJid> recipients = new HashSet<>(Arrays.asList(ALICE, BOB));

        OpenPgpElement encrypted = processor.signAndEncrypt(element, BOB, recipients, context);
        assertArrayEquals(provider.encrypted, encrypted.getOpenPgpMessageBytes());
        assertArrayEquals(element.toBytes(), provider.encryptionRequest.getContent());
        assertEquals(BOB, provider.encryptionRequest.getOwnJid());
        assertEquals(recipients, provider.encryptionRequest.getRecipients());
        assertSame(context, provider.encryptionRequest.getContext());

        // The message does not have to be encrypted for everybody to whom it is addressed.
        processor.signAndEncrypt(element, BOB, Collections.singleton(ALICE), null);
        assertEquals(Collections.singleton(ALICE), provider.encryptionRequest.getRecipients());
        assertNull(provider.encryptionRequest.getContext());
    }

    @Test
    public void recipientWithoutToTest() {
        SigncryptElement element = signcrypt(ALICE);
        Set<BareJid> recipients = new HashSet<>(Arrays.asList(ALICE, CAROL));
        assertThrows(IllegalArgumentException.class, () -> processor.signAndEncrypt(element, BOB, recipients, null));
        assertNull(provider.encryptionRequest);
    }

    @Test
    public void messageCanNotBeCreatedTest() {
        for (byte[] noMessage : new byte[][] { null, {} }) {
            provider.encrypted = noMessage;
            assertThrows(OpenPgpException.class, this::signAndEncrypt);
        }

        OpenPgpException exception = new OpenPgpException("There is no key");
        provider.encryptionFailure = exception;
        assertSame(exception, assertThrows(OpenPgpException.class, this::signAndEncrypt));

        // The provider could quote what it was not able to encrypt.
        IllegalStateException defect = new IllegalStateException(SECRET, new IllegalStateException(SECRET));
        provider.encryptionDefect = defect;
        OpenPgpException thrown = assertThrows(OpenPgpException.class, this::signAndEncrypt);
        assertFalse(thrown.getMessage().contains(SECRET), thrown.getMessage());
        assertNull(thrown.getCause());
        assertArrayEquals(defect.getStackTrace(), thrown.getStackTrace());
    }

    private OpenPgpElement signAndEncrypt() throws OpenPgpException {
        return processor.signAndEncrypt(signcrypt(ALICE), BOB, Collections.singleton(ALICE), null);
    }

    private void assertContentIsRejected(Reason reason, byte[] content) {
        OpenPgpMessage message = new OpenPgpMessage(content, State.signcrypt, Collections.singletonList(SIGNATURE));
        provider.decryption = request -> message;
        for (Opening opening : openings()) {
            OpenPgpMessageRejectedException exception = assertThrows(OpenPgpMessageRejectedException.class, opening::open);
            assertEquals(reason, exception.getReason());
            assertSame(message, exception.getOpenPgpMessage());
            assertNotNull(exception.getCause());
            assertFalse(exception.getMessage().contains(SECRET), exception.getMessage());
        }
    }

    private void assertIsRejected(Reason reason, OpenPgpMessage message, Exception cause) {
        for (Opening opening : openings()) {
            assertIsRejected(reason, message, cause, opening);
        }
    }

    private static void assertIsRejected(Reason reason, OpenPgpMessage message, Exception cause, Opening opening) {
        OpenPgpMessageRejectedException exception = assertThrows(OpenPgpMessageRejectedException.class, opening::open);
        assertEquals(reason, exception.getReason());
        assertSame(message, exception.getOpenPgpMessage());
        assertSame(cause, exception.getCause());
        assertFalse(exception.getMessage().contains(SECRET), exception.getMessage());
    }

    private List<Opening> openings() {
        return Arrays.asList(() -> processor.open(request(BOB)), () -> processor.openSigncrypt(request(BOB)));
    }

    /**
     * Assert that the providers for the elements within the payload are not invoked, and that nothing is logged.
     *
     * @param runnable the code to run.
     */
    private static void assertNothingIsParsed(Runnable runnable) {
        ExtensionElementProvider<?> previous = ProviderManager.getExtensionProvider(Message.Body.ELEMENT,
                        Message.Body.NAMESPACE);
        ProviderManager.addExtensionProvider(Message.Body.ELEMENT, Message.Body.NAMESPACE,
                        new ThrowingProvider());
        try (LogRecordCounter counter = LogRecordCounter.attachTo(OpenPgpContentElementProvider.class, Level.ALL)) {
            runnable.run();
            assertEquals(0, counter.getCount());
        } finally {
            if (previous != null) {
                ProviderManager.addExtensionProvider(Message.Body.ELEMENT, Message.Body.NAMESPACE, previous);
            } else {
                ProviderManager.removeExtensionProvider(Message.Body.ELEMENT, Message.Body.NAMESPACE);
            }
        }
    }

    private static final class ThrowingProvider extends ExtensionElementProvider<ExtensionElement> {
        @Override
        public ExtensionElement parse(XmlPullParser parser, int initialDepth, XmlEnvironment xmlEnvironment,
                        JxmppContext jxmppContext) {
            throw new AssertionError("The content must not be parsed");
        }
    }

    private static OpenPgpMessage message(State state, String content, boolean isVerified) {
        return new OpenPgpMessage(content.getBytes(StandardCharsets.UTF_8), state,
                        isVerified ? Collections.singletonList(SIGNATURE) : Collections.emptyList());
    }

    private static String content(String element, Jid to) {
        return "<" + element + " xmlns='urn:xmpp:openpgp:0'><to jid='" + to + "'/><time stamp='2026-01-01T00:00:00Z'/>"
                        + "<payload><body xmlns='jabber:client'>" + SECRET + "</body></payload></" + element + ">";
    }

    private static SigncryptElement signcrypt(Jid... to) {
        return new SigncryptElement(new HashSet<>(Arrays.asList(to)),
                        Collections.singletonList(new Message.Body(null, SECRET)));
    }

    private static String getBody(OpenPgpContentElement element) {
        return element.<Message.Body>getExtension(Message.Body.ELEMENT, Message.Body.NAMESPACE).getMessage();
    }

    private static OpenPgpDecryptionRequest request(Jid outerTo) {
        Message stanza = StanzaBuilder.buildMessage()
                        .ofType(Message.Type.chat)
                        .from(JidCreate.fullFromOrThrowUnchecked(ALICE + "/resource"))
                        .to(outerTo)
                        .addExtension(ELEMENT)
                        .build();
        return new OpenPgpDecryptionRequest(null, stanza, ELEMENT, ALICE, BOB, null);
    }

    private static OpenPgpDecryptionRequest requestWithoutStanza(Object context) {
        return new OpenPgpDecryptionRequest(null, null, ELEMENT, ALICE, BOB, context);
    }

    private interface Opening {
        void open() throws OpenPgpMessageRejectedException;
    }

    private interface Decryption {
        OpenPgpMessage decrypt(OpenPgpDecryptionRequest request) throws OpenPgpException;
    }

    private static final class TestProvider implements OpenPgpProvider {
        private boolean keepRequests = true;

        private volatile Decryption decryption;
        private volatile OpenPgpDecryptionRequest decryptionRequest;

        private OpenPgpException encryptionFailure;
        private RuntimeException encryptionDefect;
        private byte[] encrypted = { (byte) 0xff, 0, 1 };
        private OpenPgpEncryptionRequest encryptionRequest;

        @Override
        public OpenPgpMessage decryptAndOrVerify(OpenPgpDecryptionRequest request) throws OpenPgpException {
            if (keepRequests) {
                decryptionRequest = request;
            }
            return decryption.decrypt(request);
        }

        @Override
        public byte[] signAndEncrypt(OpenPgpEncryptionRequest request) throws OpenPgpException {
            if (keepRequests) {
                encryptionRequest = request;
            }
            if (encryptionDefect != null) {
                throw encryptionDefect;
            }
            if (encryptionFailure != null) {
                throw encryptionFailure;
            }
            return encrypted;
        }
    }
}
