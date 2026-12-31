/*
 *
 * Copyright 2017-2021 Florian Schmaus, 2018 Paul Schaub.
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

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Set;

import javax.xml.namespace.QName;

import org.jivesoftware.smack.packet.ExtensionElement;
import org.jivesoftware.smack.packet.XmlElement;
import org.jivesoftware.smack.util.MultiMap;
import org.jivesoftware.smack.util.Objects;
import org.jivesoftware.smack.util.XmlStringBuilder;

import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.Jid;
import org.jxmpp.util.XmppDateTime;

/**
 * This class describes an OpenPGP content element. It defines the elements and fields that OpenPGP content elements
 * do have in common.
 */
public abstract class OpenPgpContentElement implements ExtensionElement {

    public static final String ELEM_TO = "to";
    public static final String ATTR_JID = "jid";
    public static final String ELEM_TIME = "time";
    public static final String ATTR_STAMP = "stamp";
    public static final String ELEM_PAYLOAD = "payload";

    private final Set<? extends Jid> to;
    private final Date timestamp;
    private final MultiMap<QName, XmlElement> payload;

    private String timestampString;

    protected OpenPgpContentElement(Set<? extends Jid> to, Date timestamp, List<? extends XmlElement> payload) {
        this.to = to;
        this.timestamp = Objects.requireNonNull(timestamp);
        this.payload = new MultiMap<>();
        for (XmlElement e : payload) {
            this.payload.put(e.getQName(), e);
        }
    }

    /**
     * Return the set of recipients.
     *
     * @return recipients.
     */
    public final Set<? extends Jid> getTo() {
        return to;
    }

    /**
     * Check if a user is one of the recipients. Only the bare JIDs are compared.
     *
     * @param jid the JID of the user.
     * @return <code>true</code> if {@link #getTo()} contains the user.
     * @since 4.6
     */
    public final boolean isAddressedTo(Jid jid) {
        BareJid bareJid = jid.asBareJid();
        for (Jid recipient : getTo()) {
            if (recipient.asBareJid().equals(bareJid)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Return the timestamp on which the encrypted element has been created.
     * <p>
     * Smack neither checks this timestamp, nor if a message was already received before. A server that knows the message is
     * able to deliver it later or more than once. Hence XEP-0373 § 3.2 recommends to verify that the timestamp is plausible,
     * or to display it to the user. This has to be done by the application.
     * </p>
     *
     * @return timestamp.
     */
    public final Date getTimestamp() {
        return timestamp;
    }

    /**
     * Return the payload of the message.
     *
     * @return payload.
     */
    public final List<XmlElement> getExtensions() {
        synchronized (payload) {
            return payload.values();
        }
    }

    /**
     * Return a list of all extensions with the given element name <em>and</em> namespace.
     * <p>
     * Changes to the returned set will update the stanza extensions, if the returned set is not the empty set.
     * </p>
     *
     * @param elementName the element name, must not be null.
     * @param namespace the namespace of the element(s), must not be null.
     * @return a set of all matching extensions.
     */
    public List<XmlElement> getExtensions(String elementName, String namespace) {
        QName key = new QName(namespace, elementName);
        return payload.getAll(key);
    }

    /**
     * Returns the first extension of this stanza that has the given namespace.
     * <p>
     * When possible, use {@link #getExtension(String, String)} instead.
     * </p>
     *
     * @param namespace the namespace of the extension that is desired.
     * @return the stanza extension with the given namespace.
     */
    public XmlElement getExtension(String namespace) {
        for (XmlElement element : getExtensions()) {
            if (element.getNamespace().equals(namespace)) {
                return element;
            }
        }
        return null;
    }

    /**
     * Returns the first extension that matches the specified element name and
     * namespace, or <code>null</code> if it doesn't exist. Extensions are
     * arbitrary XML elements in standard XMPP stanzas.
     *
     * @param elementName the XML element name of the extension.
     * @param namespace the XML element namespace of the extension.
     * @param <E> type of the element.
     * @return the extension, or <code>null</code> if it doesn't exist.
     */
    @SuppressWarnings({"unchecked", "TypeParameterUnusedInFormals"})
    public <E extends XmlElement> E getExtension(String elementName, String namespace) {
        if (namespace == null) {
            return null;
        }
        QName key = new QName(namespace, elementName);
        synchronized (payload) {
            return (E) payload.getFirst(key);
        }
    }

    @Override
    public String getNamespace() {
        return OpenPgpElement.NAMESPACE;
    }

    protected void ensureTimestampStringSet() {
        if (timestampString != null) return;

        timestampString = XmppDateTime.formatXEP0082Date(timestamp);
    }

    protected void addCommonXml(XmlStringBuilder xml) {
        for (Jid toJid : to != null ? to : Collections.<Jid>emptySet()) {
            xml.halfOpenElement(ELEM_TO).attribute(ATTR_JID, toJid).closeEmptyElement();
        }

        ensureTimestampStringSet();
        xml.halfOpenElement(ELEM_TIME).attribute(ATTR_STAMP, timestampString).closeEmptyElement();

        xml.openElement(ELEM_PAYLOAD);
        for (XmlElement element : payload.values()) {
            xml.append(element.toXML(getNamespace()));
        }
        xml.closeElement(ELEM_PAYLOAD);
    }

    /**
     * Get the UTF-8 encoded XML representation of this element. This is exactly what gets signed and encrypted.
     * <p>
     * The length can be used to choose a padding, so that the size of the message tells nothing about its content. Measure it
     * with a padding of one character, and not with an empty one, because the latter is written as <code>&lt;rpad/&gt;</code>
     * and is therefore shorter than <code>&lt;rpad&gt;&lt;/rpad&gt;</code>.
     * </p>
     *
     * @return the bytes of the XML representation.
     * @since 4.6
     */
    public final byte[] toBytes() {
        return toXML().toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Return a {@link ByteArrayInputStream} that reads the bytes of the XML representation of this element.
     *
     * @return InputStream over xml.
     */
    public InputStream toInputStream() {
        return new ByteArrayInputStream(toBytes());
    }
}
