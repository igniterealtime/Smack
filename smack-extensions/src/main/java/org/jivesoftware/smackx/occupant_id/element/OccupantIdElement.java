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
package org.jivesoftware.smackx.occupant_id.element;

import javax.xml.namespace.QName;

import org.jivesoftware.smack.packet.ExtensionElement;
import org.jivesoftware.smack.packet.StanzaView;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.util.EqualsUtil;
import org.jivesoftware.smack.util.HashCode;
import org.jivesoftware.smack.util.StringUtils;
import org.jivesoftware.smack.util.XmlStringBuilder;

/**
 * An occupant identifier, as specified by XEP-0421: Occupant identifiers for semi-anonymous MUCs.
 * <p>
 * A MUC room which supports occupant identifiers adds this element to every message and every presence it sends. The
 * identifier of a user stays the same if the user changes the nickname, or leaves the room and joins it again. This
 * allows to recognize an occupant even if the room does not reveal the real address of its occupants. The same user
 * usually has different identifiers in different rooms, hence an identifier is only meaningful together with the
 * address of the room.
 * </p>
 * <h2>Occupant identifiers can be forged if the room does not support them</h2>
 * <p>
 * This element <b>must be ignored</b> if the room does not announce the feature {@value #NAMESPACE} via service
 * discovery (XEP-0030). Only a room which supports occupant identifiers replaces the ones sent by its occupants. Every
 * other room forwards them unchanged, so that any occupant can use the identifier of somebody else. Smack does
 * <b>not</b> perform this check, neither when the element is parsed nor in {@link #from(StanzaView)}. Use
 * {@link org.jivesoftware.smackx.disco.ServiceDiscoveryManager#supportsFeature(org.jxmpp.jid.Jid, CharSequence)} with
 * the bare address of the room:
 * </p>
 * <pre>{@code
 * EntityBareJid room = multiUserChat.getRoom();
 * boolean trustOccupantIds = ServiceDiscoveryManager.getInstanceFor(connection)
 *                 .supportsFeature(room, OccupantIdElement.NAMESPACE);
 * }</pre>
 * <p>
 * This method sends a request to the room and waits for the response. Therefore do not invoke it for every stanza, but
 * remember the result. As the support can be enabled and disabled per room at any time, determine it again after the
 * room was joined again, and if the room announces that its configuration changed, that is, if it sends the MUC status
 * code 104 (XEP-0045).
 * </p>
 * <p>
 * Messages and presences sent by a MUC room contain at most one occupant identifier.
 * </p>
 *
 * @see <a href="https://xmpp.org/extensions/xep-0421.html">XEP-0421: Occupant identifiers for semi-anonymous MUCs</a>
 */
public final class OccupantIdElement implements ExtensionElement {

    public static final String ELEMENT = "occupant-id";
    public static final String NAMESPACE = "urn:xmpp:occupant-id:0";
    public static final QName QNAME = new QName(NAMESPACE, ELEMENT);

    public static final String ATTR_ID = "id";

    private final String id;

    /**
     * Create a new occupant identifier element.
     *
     * @param id the occupant identifier, must not be null nor the empty string.
     */
    public OccupantIdElement(String id) {
        this.id = StringUtils.requireNotNullNorEmpty(id, "The occupant identifier must not be null nor empty");
    }

    /**
     * Get the occupant identifier. This is an opaque string, which should only be compared with the identifiers of
     * other stanzas from the same room.
     *
     * @return the occupant identifier.
     */
    public String getId() {
        return id;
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
    public XmlStringBuilder toXML(XmlEnvironment enclosingNamespace) {
        return new XmlStringBuilder(this, enclosingNamespace)
                        .attribute(ATTR_ID, id)
                        .closeEmptyElement();
    }

    @Override
    public int hashCode() {
        return HashCode.builder()
                        .append(id)
                        .build();
    }

    @Override
    public boolean equals(Object other) {
        return EqualsUtil.equals(this, other, (e, o) -> e.append(id, o.id));
    }

    /**
     * Get the occupant identifier element of the given message or presence.
     * <p>
     * The element must be ignored if the room which sent the stanza does not announce support for occupant identifiers,
     * as it may be forged in this case. This method does not check this, see {@link OccupantIdElement} for how to do it.
     * </p>
     *
     * @param stanza the message or presence sent by a MUC room.
     * @return the occupant identifier element or <code>null</code> if the stanza contains none.
     */
    public static OccupantIdElement from(StanzaView stanza) {
        return stanza.getExtension(OccupantIdElement.class);
    }

}
