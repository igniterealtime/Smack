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
package org.jivesoftware.smack.sasl.packet;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

import javax.xml.namespace.QName;

import org.jivesoftware.smack.packet.ExtensionElement;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.util.XmlStringBuilder;

/**
 * The stream feature which announces the channel binding types supported by the server.
 *
 * @see <a href="https://xmpp.org/extensions/xep-0440.html">XEP-0440: SASL Channel-Binding Type Capability</a>
 */
public final class SaslChannelBindingFeature implements ExtensionElement {

    public static final String ELEMENT = "sasl-channel-binding";
    public static final String NAMESPACE = "urn:xmpp:sasl-cb:0";
    public static final QName QNAME = new QName(NAMESPACE, ELEMENT);

    static final String CHANNEL_BINDING_ELEMENT = "channel-binding";

    /**
     * The name of the channel binding type 'tls-exporter'.
     *
     * @see <a href="https://www.rfc-editor.org/rfc/rfc9266">RFC 9266</a>
     */
    public static final String TLS_EXPORTER = "tls-exporter";

    /**
     * The name of the channel binding type 'tls-server-end-point'.
     *
     * @see <a href="https://www.rfc-editor.org/rfc/rfc5929#section-4">RFC 5929 § 4</a>
     */
    public static final String TLS_SERVER_END_POINT = "tls-server-end-point";

    private final Set<String> channelBindingTypes;

    public SaslChannelBindingFeature(Collection<String> channelBindingTypes) {
        this.channelBindingTypes = Collections.unmodifiableSet(new LinkedHashSet<>(channelBindingTypes));
    }

    /**
     * Get the names of the announced channel binding types, including the ones not supported by Smack.
     *
     * @return the names of the announced channel binding types.
     */
    public Set<String> getChannelBindingTypes() {
        return channelBindingTypes;
    }

    @Override
    public String getElementName() {
        return ELEMENT;
    }

    @Override
    public String getNamespace() {
        return NAMESPACE;
    }

    @Override
    public XmlStringBuilder toXML(XmlEnvironment enclosingXmlEnvironment) {
        XmlStringBuilder xml = new XmlStringBuilder(this, enclosingXmlEnvironment);
        xml.rightAngleBracket();
        for (String channelBindingType : channelBindingTypes) {
            xml.halfOpenElement(CHANNEL_BINDING_ELEMENT)
                .attribute("type", channelBindingType)
                .closeEmptyElement();
        }
        xml.closeElement(this);
        return xml;
    }
}
