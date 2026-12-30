/*
 *
 * Copyright 2017-2019 Florian Schmaus, 2018 Paul Schaub.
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
package org.jivesoftware.smackx.ox.element;

import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Set;

import org.jivesoftware.smack.packet.XmlElement;
import org.jivesoftware.smack.util.XmlStringBuilder;

import org.jxmpp.jid.Jid;

/**
 * This class describes an OpenPGP content element which is encrypted, but not signed.
 */
public class CryptElement extends EncryptedOpenPgpContentElement {

    public static final String ELEMENT = "crypt";

    /**
     * Create a new crypt element.
     *
     * @param to the recipients, may be <code>null</code> or empty.
     * @param rpad the random padding, may be <code>null</code>.
     * @param timestamp the time when the element was created.
     * @param payload the payload.
     */
    public CryptElement(Set<? extends Jid> to, String rpad, Date timestamp, List<? extends XmlElement> payload) {
        super(nullToEmpty(to), rpad, timestamp, payload);
    }

    /**
     * Create a new crypt element with the current time and a random padding.
     *
     * @param to the recipients, may be <code>null</code> or empty.
     * @param payload the payload.
     */
    public CryptElement(Set<? extends Jid> to, List<? extends XmlElement> payload) {
        super(nullToEmpty(to), payload);
    }

    private static Set<? extends Jid> nullToEmpty(Set<? extends Jid> to) {
        return to != null ? to : Collections.<Jid>emptySet();
    }

    @Override
    public String getElementName() {
        return ELEMENT;
    }

    @Override
    public XmlStringBuilder toXML(org.jivesoftware.smack.packet.XmlEnvironment enclosingNamespace) {
        XmlStringBuilder xml = new XmlStringBuilder(this).rightAngleBracket();
        addCommonXml(xml);
        xml.closeElement(this);
        return xml;
    }

}
