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
package org.jivesoftware.smack.sm.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import javax.xml.namespace.QName;

import org.jivesoftware.smack.packet.Nonza;
import org.jivesoftware.smack.packet.StanzaError;
import org.jivesoftware.smack.provider.NonzaProvider;
import org.jivesoftware.smack.provider.ProviderManager;
import org.jivesoftware.smack.sm.StreamManagementModuleDescriptor;
import org.jivesoftware.smack.sm.packet.StreamManagement;
import org.jivesoftware.smack.sm.packet.StreamManagement.AckAnswer;
import org.jivesoftware.smack.sm.packet.StreamManagement.AckRequest;
import org.jivesoftware.smack.sm.packet.StreamManagement.Enable;
import org.jivesoftware.smack.sm.packet.StreamManagement.Enabled;
import org.jivesoftware.smack.sm.packet.StreamManagement.Failed;
import org.jivesoftware.smack.sm.packet.StreamManagement.Resume;
import org.jivesoftware.smack.sm.packet.StreamManagement.Resumed;
import org.jivesoftware.smack.sm.packet.StreamManagement.StreamManagementFeature;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.PacketParserUtils;
import org.jivesoftware.smack.util.XmppElementUtil;
import org.jivesoftware.smack.xml.XmlPullParser;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

public class StreamManagementNonzaProviderTest extends SmackTestSuite {

    @BeforeAll
    public static void initializeModuleDescriptor() throws ClassNotFoundException {
        // The providers are registered when the module descriptor class is initialized.
        Class.forName(StreamManagementModuleDescriptor.class.getName(), true,
                        StreamManagementModuleDescriptor.class.getClassLoader());
    }

    @SuppressWarnings("unchecked")
    private static <N extends Nonza> N parse(String xml, Class<N> nonzaClass) throws Exception {
        QName qname = XmppElementUtil.getQNameFor(nonzaClass);
        NonzaProvider<? extends Nonza> provider = ProviderManager.getNonzaProvider(qname);
        assertNotNull(provider, "No provider registered for " + qname);

        XmlPullParser parser = PacketParserUtils.getParserFor(xml);
        assertEquals(qname, parser.getQName());
        Nonza nonza = provider.parse(parser);
        assertSame(nonzaClass, nonza.getClass());
        return (N) nonza;
    }

    @Test
    public void qnames() {
        assertEquals(new QName(StreamManagement.NAMESPACE, "enable"), XmppElementUtil.getQNameFor(Enable.class));
        assertEquals(new QName(StreamManagement.NAMESPACE, "enabled"), XmppElementUtil.getQNameFor(Enabled.class));
        assertEquals(new QName(StreamManagement.NAMESPACE, "failed"), XmppElementUtil.getQNameFor(Failed.class));
        assertEquals(new QName(StreamManagement.NAMESPACE, "resume"), XmppElementUtil.getQNameFor(Resume.class));
        assertEquals(new QName(StreamManagement.NAMESPACE, "resumed"), XmppElementUtil.getQNameFor(Resumed.class));
        assertEquals(new QName(StreamManagement.NAMESPACE, "a"), XmppElementUtil.getQNameFor(AckAnswer.class));
        assertEquals(new QName(StreamManagement.NAMESPACE, "r"), XmppElementUtil.getQNameFor(AckRequest.class));
    }

    @Test
    public void streamFeatureProviderIsRegistered() {
        assertNotNull(ProviderManager.getStreamFeatureProvider(StreamManagementFeature.ELEMENT, StreamManagement.NAMESPACE));
    }

    @Test
    public void enabled() throws Exception {
        Enabled enabled = parse("<enabled xmlns='urn:xmpp:sm:3' id='some-long-sm-id' resume='true' max='600'/>",
                        Enabled.class);
        assertEquals("some-long-sm-id", enabled.getId());
        assertTrue(enabled.isResumeSet());
        assertEquals(600, enabled.getMaxResumptionTime());
    }

    @Test
    public void resumed() throws Exception {
        Resumed resumed = parse("<resumed xmlns='urn:xmpp:sm:3' h='42' previd='some-long-sm-id'/>", Resumed.class);
        assertEquals(42, resumed.getHandledCount());
        assertEquals("some-long-sm-id", resumed.getPrevId());
    }

    @Test
    public void failedWithHandledCount() throws Exception {
        Failed failed = parse("<failed xmlns='urn:xmpp:sm:3' h='20'>"
                        + "<item-not-found xmlns='urn:ietf:params:xml:ns:xmpp-stanzas'/>"
                        + "</failed>", Failed.class);
        assertEquals(StanzaError.Condition.item_not_found, failed.getStanzaErrorCondition());
        assertEquals(Long.valueOf(20), failed.getHandledCount());

        // The XML representation of the element can be parsed again.
        Failed reparsed = parse(failed.toXML().toString(), Failed.class);
        assertEquals(StanzaError.Condition.item_not_found, reparsed.getStanzaErrorCondition());
        assertEquals(Long.valueOf(20), reparsed.getHandledCount());
    }

    @Test
    public void failedWithoutHandledCount() throws Exception {
        Failed failed = parse("<failed xmlns='urn:xmpp:sm:3'/>", Failed.class);
        assertNull(failed.getStanzaErrorCondition());
        assertNull(failed.getHandledCount());
    }

    @Test
    public void ackAnswer() throws Exception {
        AckAnswer ackAnswer = parse("<a xmlns='urn:xmpp:sm:3' h='1337'/>", AckAnswer.class);
        assertEquals(1337, ackAnswer.getHandledCount());
    }

    @Test
    public void ackRequest() throws Exception {
        AckRequest ackRequest = parse("<r xmlns='urn:xmpp:sm:3'/>", AckRequest.class);
        assertSame(AckRequest.INSTANCE, ackRequest);
    }
}
