/*
 *
 * Copyright 2026 Edward Tie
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
package org.jivesoftware.smackx.rtt.packet;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import javax.xml.namespace.QName;

import org.jivesoftware.smack.packet.StanzaView;
import org.jivesoftware.smack.packet.XmlElement;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.util.XmlStringBuilder;

/** A real-time text update as defined by XEP-0301. */
public final class RttElement implements XmlElement {

    public static final String ELEMENT = "rtt";
    public static final String NAMESPACE = "urn:xmpp:rtt:0";
    public static final QName QNAME = new QName(NAMESPACE, ELEMENT);

    public enum Event {
        newMessage("new"),
        reset("reset"),
        edit("edit"),
        init("init"),
        cancel("cancel");

        private final String xmlValue;

        Event(String xmlValue) {
            this.xmlValue = xmlValue;
        }

        public static Event fromXml(String value) {
            if (value == null) {
                return edit;
            }
            for (Event event : values()) {
                if (event.xmlValue.equals(value)) {
                    return event;
                }
            }
            return null;
        }
    }

    /** One insert, erase, or wait operation. Positions and lengths count Unicode code points. */
    public static final class Action {
        public enum Kind {
            insert, erase, wait
        }

        private final Kind kind;
        private final Integer position;
        private final int length;
        private final String text;

        private Action(Kind kind, Integer position, int length, String text) {
            if ((position != null && position < 0) || length < 0) {
                throw new IllegalArgumentException("Negative RTT position or length");
            }
            this.kind = kind;
            this.position = position;
            this.length = length;
            this.text = text;
        }

        public static Action insert(Integer position, String text) {
            return new Action(Kind.insert, position, 0, Objects.requireNonNull(text));
        }

        public static Action erase(Integer position, int length) {
            return new Action(Kind.erase, position, length, null);
        }

        public static Action waitFor(int milliseconds) {
            return new Action(Kind.wait, null, milliseconds, null);
        }

        public Kind getKind() {
            return kind;
        }

        public Integer getPosition() {
            return position;
        }

        public int getLength() {
            return length;
        }

        public String getText() {
            return text;
        }

        private void appendTo(XmlStringBuilder xml) {
            switch (kind) {
            case insert:
                xml.halfOpenElement("t").optIntAttribute("p", position).rightAngleBracket();
                xml.escape(text).closeElement("t");
                break;
            case erase:
                xml.halfOpenElement("e").optIntAttribute("p", position);
                if (length != 1) {
                    xml.attribute("n", length);
                }
                xml.closeEmptyElement();
                break;
            case wait:
                xml.halfOpenElement("w").attribute("n", length).closeEmptyElement();
                break;
            }
        }
    }

    private final int sequence;
    private final Event event;
    private final String id;
    private final List<Action> actions;

    public RttElement(int sequence, Event event, String id, List<Action> actions) {
        if (sequence < 0) {
            throw new IllegalArgumentException("RTT sequence must be a non-negative 31-bit integer");
        }
        this.sequence = sequence;
        this.event = Objects.requireNonNull(event);
        this.id = id;
        List<Action> actionCopy = new ArrayList<>(actions.size());
        for (Action action : actions) {
            actionCopy.add(Objects.requireNonNull(action));
        }
        this.actions = Collections.unmodifiableList(actionCopy);
        if ((event == Event.init || event == Event.cancel) && !this.actions.isEmpty()) {
            throw new IllegalArgumentException("RTT init and cancel must not contain actions");
        }
    }

    public static RttElement from(StanzaView stanza) {
        XmlElement extension = stanza.getExtension(QNAME);
        return extension instanceof RttElement ? (RttElement) extension : null;
    }

    public int getSequence() {
        return sequence;
    }

    public Event getEvent() {
        return event;
    }

    public String getId() {
        return id;
    }

    public List<Action> getActions() {
        return actions;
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
        XmlStringBuilder xml = new XmlStringBuilder(this, enclosingNamespace);
        xml.attribute("seq", sequence);
        if (event != Event.edit) {
            xml.attribute("event", event.xmlValue);
        }
        xml.optAttribute("id", id);
        if (actions.isEmpty()) {
            return xml.closeEmptyElement();
        }
        xml.rightAngleBracket();
        for (Action action : actions) {
            action.appendTo(xml);
        }
        return xml.closeElement(ELEMENT);
    }
}
