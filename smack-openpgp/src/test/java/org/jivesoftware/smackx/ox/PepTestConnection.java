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
package org.jivesoftware.smackx.ox;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.packet.IQ;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.parsing.SmackParsingException;
import org.jivesoftware.smack.util.PacketParserUtils;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jxmpp.JxmppContext;

/**
 * A connection to a server with a minimal PEP service. It does not distinguish between the nodes of different users.
 */
final class PepTestConnection extends DummyConnection {

    static final String PUBLIC_KEYS = "urn:xmpp:openpgp:0:public-keys";
    static final String SECRET_KEY = "urn:xmpp:openpgp:0:secret-key";

    /**
     * The item of each node, or an empty string if there is none.
     */
    final Map<String, String> nodes = new HashMap<>();

    /**
     * Stanza error conditions to return instead of the items of a node.
     */
    final Map<String, String> errors = new HashMap<>();

    boolean refuseCreateWithConfiguration;

    /**
     * The items of the roster, or <code>null</code> if the server returns an error.
     */
    String rosterItems;

    /**
     * Is run before the items of a node are returned, may be <code>null</code>.
     */
    Runnable beforeItems;

    private final Map<String, String> accessModels = new HashMap<>();

    private final List<String> requests = new ArrayList<>();

    PepTestConnection() throws SmackException, IOException, XMPPException, InterruptedException {
        connect();
        login();
        requests.clear();
    }

    /**
     * Get the PubSub requests that were sent since this method was called the last time.
     *
     * @return the type of the requests and the name of the node.
     */
    synchronized List<String> takeRequests() {
        List<String> result = new ArrayList<>(requests);
        requests.clear();
        return result;
    }

    synchronized void setAccessModel(String node, String accessModel) {
        accessModels.put(node, accessModel);
    }

    synchronized String getAccessModel(String node) {
        return accessModels.get(node);
    }

    @Override
    protected void sendInternal(TopLevelStreamElement element) {
        if (!(element instanceof IQ) || !((IQ) element).isRequestIQ()) {
            return;
        }

        IQ request = (IQ) element;
        String attributes = "xmlns='jabber:client' id='" + request.getStanzaId() + "' to='" + getUser() + "' from='"
                        + (request.getTo() != null ? request.getTo() : getUser().asBareJid()) + "'";
        String result = getResult(request);
        String response;
        if (result.startsWith("<") || result.isEmpty()) {
            response = "<iq " + attributes + " type='result'>" + result + "</iq>";
        } else {
            response = "<iq " + attributes + " type='error'><error type='cancel'><" + result
                            + " xmlns='urn:ietf:params:xml:ns:xmpp-stanzas'/></error></iq>";
        }

        try {
            processStanza(PacketParserUtils.parseStanza(PacketParserUtils.getParserFor(response), XmlEnvironment.EMPTY,
                            JxmppContext.getDefaultContext()));
        } catch (XmlPullParserException | IOException | SmackParsingException e) {
            throw new AssertionError(e);
        }
    }

    @Override
    protected void sendNonBlockingInternal(TopLevelStreamElement element) {
        sendInternal(element);
    }

    /**
     * Process a request.
     *
     * @param request the request.
     * @return the content of the result, or the condition of the stanza error.
     */
    private synchronized String getResult(IQ request) {
        String xml = request.toXML().toString();
        String node = find("node='([^']*)'", xml);
        if (xml.contains("http://jabber.org/protocol/disco#info")) {
            if (node == null) {
                return "<query xmlns='http://jabber.org/protocol/disco#info'>"
                                + "<feature var='http://jabber.org/protocol/pubsub#access-whitelist'/></query>";
            }
            requests.add("info " + node);
            return nodes.containsKey(node) ? "<query xmlns='http://jabber.org/protocol/disco#info' node='" + node
                            + "'><identity category='pubsub' type='leaf'/></query>" : "item-not-found";
        } else if (xml.contains("jabber:iq:roster") && rosterItems != null) {
            return "<query xmlns='jabber:iq:roster'>" + rosterItems + "</query>";
        } else if (xml.contains("<create ")) {
            String accessModel = find("access_model.*?<value>(.*?)</value>", xml);
            requests.add("create " + node);
            if (accessModel != null && refuseCreateWithConfiguration) {
                return "not-acceptable";
            }
            nodes.put(node, "");
            accessModels.put(node, accessModel != null ? accessModel : "presence");
            return "";
        } else if (xml.contains("<delete ")) {
            requests.add("delete " + node);
            accessModels.remove(node);
            return nodes.remove(node) != null ? "" : "item-not-found";
        } else if (xml.contains("<configure ")) {
            requests.add((request.getType() == IQ.Type.set ? "configure " : "configuration ") + node);
            if (!nodes.containsKey(node)) {
                return "item-not-found";
            }
            if (request.getType() == IQ.Type.set) {
                accessModels.put(node, find("access_model.*?<value>(.*?)</value>", xml));
                return "";
            }
            return "<pubsub xmlns='http://jabber.org/protocol/pubsub#owner'><configure node='" + node
                            + "'><x xmlns='jabber:x:data' type='form'><field var='FORM_TYPE' type='hidden'>"
                            + "<value>http://jabber.org/protocol/pubsub#node_config</value></field>"
                            + "<field var='pubsub#access_model' type='list-single'><option><value>open</value></option>"
                            + "<option><value>presence</value></option><option><value>whitelist</value></option><value>"
                            + accessModels.getOrDefault(node, "open") + "</value></field></x></configure></pubsub>";
        } else if (xml.contains("<publish ")) {
            requests.add("publish " + node);
            nodes.put(node, find("(<item.*</item>)", xml));
            return "";
        } else if (xml.contains("<items ")) {
            requests.add("items " + node);
            if (beforeItems != null) {
                beforeItems.run();
            }
            if (errors.containsKey(node)) {
                return errors.get(node);
            }
            return nodes.containsKey(node) ? "<pubsub xmlns='http://jabber.org/protocol/pubsub'><items node='" + node
                            + "'>" + nodes.get(node) + "</items></pubsub>" : "item-not-found";
        }
        return "feature-not-implemented";
    }

    private static String find(String pattern, String xml) {
        Matcher matcher = Pattern.compile(pattern, Pattern.DOTALL).matcher(xml);
        return matcher.find() ? matcher.group(1) : null;
    }
}
