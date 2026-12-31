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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.jivesoftware.smackx.ox.element.OpenPgpElement;

import org.junit.jupiter.api.Test;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.JidTestUtil;

/**
 * Tests {@link OpenPgpEncryptionRequest} and {@link OpenPgpDecryptionRequest}.
 */
public class OpenPgpRequestTest extends SmackTestSuite {

    private static final BareJid ALICE = JidTestUtil.BARE_JID_1;
    private static final BareJid BOB = JidTestUtil.BARE_JID_2;

    @Test
    public void argumentsAreCopiedTest() {
        byte[] content = { 1, 2, 3 };
        Set<BareJid> recipients = new HashSet<>(Collections.singleton(ALICE));
        OpenPgpEncryptionRequest request = new OpenPgpEncryptionRequest(content, BOB, recipients, null);

        content[0] = 0;
        recipients.add(BOB);
        request.getContent()[0] = 0;

        assertArrayEquals(new byte[] { 1, 2, 3 }, request.getContent());
        assertEquals(BOB, request.getOwnJid());
        assertEquals(Collections.singleton(ALICE), request.getRecipients());
        assertThrows(UnsupportedOperationException.class, () -> request.getRecipients().add(BOB));
    }

    /**
     * Smack does not know what the context is, and may not even be allowed to look at it.
     */
    @Test
    public void contextIsOnlyPassedOnTest() {
        Object context = new Object() {
            @Override
            public int hashCode() {
                throw new AssertionError();
            }

            @SuppressWarnings("EqualsWhichDoesntCheckParameterClass")
            @Override
            public boolean equals(Object other) {
                throw new AssertionError();
            }

            @Override
            public String toString() {
                throw new AssertionError();
            }
        };
        OpenPgpElement element = new OpenPgpElement("AAAA");
        assertSame(context, new OpenPgpDecryptionRequest(null, null, element, ALICE, BOB, context).getContext());
        assertNull(new OpenPgpDecryptionRequest(null, null, element, ALICE, BOB, null).getContext());

        Set<BareJid> recipients = Collections.singleton(ALICE);
        assertSame(context, new OpenPgpEncryptionRequest(new byte[0], BOB, recipients, context).getContext());
        assertNull(new OpenPgpEncryptionRequest(new byte[0], BOB, recipients, null).getContext());
    }
}
