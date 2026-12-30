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
package org.jivesoftware.smackx.omemo;

import static org.junit.Assert.assertEquals;

import java.util.Collections;

import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.jivesoftware.smackx.eme.element.ExplicitMessageEncryptionElement;
import org.jivesoftware.smackx.omemo.element.OmemoElement_VAxolotl;
import org.jivesoftware.smackx.omemo.element.OmemoHeaderElement_VAxolotl;

import org.junit.Test;
import org.jxmpp.jid.JidTestUtil;

public class OmemoMessageTest extends SmackTestSuite {

    @Test
    public void explicitMessageEncryptionElementHasNoName() {
        byte[] bytes = new byte[12];
        OmemoElement_VAxolotl element = new OmemoElement_VAxolotl(
                        new OmemoHeaderElement_VAxolotl(1, Collections.emptyList(), bytes), bytes);
        OmemoMessage.Sent sent = new OmemoMessage.Sent(element, bytes, bytes, Collections.emptySet(),
                        Collections.emptyMap());

        Message message = sent.buildMessage(StanzaBuilder.buildMessage(), JidTestUtil.BARE_JID_1);

        assertEquals("<encryption xmlns='urn:xmpp:eme:0' namespace='eu.siacs.conversations.axolotl'/>",
                        ExplicitMessageEncryptionElement.from(message).toXML().toString());
    }
}
