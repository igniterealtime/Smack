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
package org.jivesoftware.smackx.disco;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.packet.IQ;
import org.jivesoftware.smack.packet.TopLevelStreamElement;

import org.jivesoftware.smackx.bytestreams.socks5.packet.Bytestream;
import org.jivesoftware.smackx.disco.packet.DiscoverInfo;
import org.jivesoftware.smackx.disco.packet.DiscoverInfoBuilder;
import org.jivesoftware.smackx.disco.packet.DiscoverItems;

import org.jxmpp.jid.Jid;
import org.jxmpp.jid.impl.JidCreate;
import org.jxmpp.jid.parts.Resourcepart;

/**
 * A connection to a server with configurable services, of which some may never respond.
 */
public final class DiscoServerConnection extends DummyConnection {

    public static final int REPLY_TIMEOUT = 1000;
    public static final String FEATURE = "urn:example:feature";

    private final Map<Jid, Boolean> services = new LinkedHashMap<>();
    private final Set<Jid> proxies = new HashSet<>();

    /**
     * The IQ requests sent by the client.
     */
    public final List<IQ> requests = new CopyOnWriteArrayList<>();

    /**
     * If greater than zero, then the responses of the services are held back until there are that many of them, and are
     * then sent in reverse order.
     */
    public int holdBackResponses;

    /**
     * If not <code>null</code>, then invoked instead of responding to a request for the stream hosts of a proxy.
     */
    public Runnable streamHostsRequestHandler;

    private final List<IQ> heldBackResponses = new ArrayList<>();

    public DiscoServerConnection() {
        setReplyTimeout(REPLY_TIMEOUT);
    }

    public Jid addService(String address, boolean responsive) {
        Jid jid = JidCreate.fromOrThrowUnchecked(address);
        services.put(jid, responsive);
        return jid;
    }

    public Jid addProxy(String address) {
        Jid jid = addService(address, true);
        proxies.add(jid);
        return jid;
    }

    public long countRequests(Class<? extends IQ> requestClass) {
        return requests.stream().filter(requestClass::isInstance).count();
    }

    @Override
    protected void loginInternal(String username, String password, Resourcepart resource) throws XMPPException {
        super.loginInternal(username, password, resource);
        // Not done by DummyConnection, but by all real connections.
        callConnectionAuthenticatedListener(false);
    }

    @Override
    protected void sendInternal(TopLevelStreamElement element) {
        super.sendInternal(element);

        if (!(element instanceof IQ)) return;

        IQ request = (IQ) element;
        requests.add(request);

        Jid to = request.getTo();
        boolean isService = services.containsKey(to);
        if (isService && !services.get(to)) return;

        IQ response;
        if (request instanceof DiscoverInfo) {
            DiscoverInfoBuilder builder = DiscoverInfo.builder(request.getStanzaId());
            if (proxies.contains(to)) {
                builder.addIdentity(new DiscoverInfo.Identity("proxy", "bytestreams"));
            } else if (isService) {
                builder.addFeature(FEATURE);
            }
            response = builder.build();
        } else if (request instanceof DiscoverItems) {
            DiscoverItems items = new DiscoverItems();
            for (Jid service : services.keySet()) {
                items.addItem(new DiscoverItems.Item(service));
            }
            response = items;
        } else if (request instanceof Bytestream) {
            if (streamHostsRequestHandler != null) {
                streamHostsRequestHandler.run();
                return;
            }
            Bytestream bytestream = new Bytestream();
            bytestream.addStreamHost(to, "192.0.2.1", 1080);
            response = bytestream;
        } else {
            return;
        }

        response.setType(IQ.Type.result);
        response.setStanzaId(request.getStanzaId());
        response.setFrom(to);
        response.setTo(request.getFrom());

        if (isService && holdBackResponses > 0) {
            heldBackResponses.add(response);
            if (heldBackResponses.size() < holdBackResponses) return;

            Collections.reverse(heldBackResponses);
            heldBackResponses.forEach(this::processStanza);
            heldBackResponses.clear();
        } else {
            processStanza(response);
        }
    }
}
