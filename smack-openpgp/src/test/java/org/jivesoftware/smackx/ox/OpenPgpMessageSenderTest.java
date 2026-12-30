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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;
import org.jivesoftware.smackx.ox.store.filebased.FileBasedOpenPgpStore;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.JidTestUtil;
import org.pgpainless.key.OpenPgpV4Fingerprint;

/**
 * Tests the contact that {@link OpenPgpDecryptionRequest#getSenderContact(OpenPgpStore)} returns.
 */
public class OpenPgpMessageSenderTest extends SmackTestSuite {

    @TempDir
    private Path directory;

    /**
     * The contact may be a subclass that is provided by the application. A method that is not overridden would ignore it.
     */
    @Test
    public void everyMethodIsDelegatedTest() {
        Set<String> delegatedMethods = new HashSet<>();
        for (Method method : OpenPgpMessageSender.class.getDeclaredMethods()) {
            delegatedMethods.add(getSignature(method));
        }

        List<String> missingMethods = new ArrayList<>();
        for (Method method : OpenPgpContact.class.getDeclaredMethods()) {
            int modifiers = method.getModifiers();
            boolean isVisible = Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers);
            if (!isVisible || Modifier.isStatic(modifiers) || Modifier.isFinal(modifiers) || method.isSynthetic()) {
                continue;
            }
            if (!delegatedMethods.contains(getSignature(method))) {
                missingMethods.add(getSignature(method));
            }
        }
        assertEquals(Collections.emptyList(), missingMethods);
    }

    private static String getSignature(Method method) {
        return method.getName() + Arrays.toString(method.getParameterTypes());
    }

    @Test
    public void contactOfStoreIsUsedTest() {
        Map<OpenPgpV4Fingerprint, Throwable> expectedKeys = Collections.singletonMap(
                        new OpenPgpV4Fingerprint("0123456789ABCDEF0123456789ABCDEF01234567"), new IllegalStateException());
        OpenPgpStore store = new FileBasedOpenPgpStore(directory.toFile()) {
            @Override
            public synchronized OpenPgpContact getOpenPgpContact(BareJid jid) {
                return new OpenPgpContact(jid, this) {
                    @Override
                    public Map<OpenPgpV4Fingerprint, Throwable> getUnfetchableKeys() {
                        return expectedKeys;
                    }
                };
            }
        };
        OpenPgpDecryptionRequest request = new OpenPgpDecryptionRequest(null, null, new OpenPgpElement("AAAA"),
                        JidTestUtil.BARE_JID_1, JidTestUtil.BARE_JID_2);

        OpenPgpContact sender = request.getSenderContact(store);
        assertEquals(JidTestUtil.BARE_JID_1, sender.getJid());
        assertSame(expectedKeys, sender.getUnfetchableKeys());
    }
}
