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
package org.jivesoftware.smackx.httpfileupload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.MalformedURLException;
import java.net.URL;
import java.util.concurrent.TimeUnit;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.packet.IQ;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.jivesoftware.smackx.disco.packet.DiscoverInfo;
import org.jivesoftware.smackx.disco.packet.DiscoverInfoBuilder;
import org.jivesoftware.smackx.disco.packet.DiscoverItems;
import org.jivesoftware.smackx.httpfileupload.element.Slot;
import org.jivesoftware.smackx.httpfileupload.element.SlotRequest;

import org.junit.jupiter.api.Test;
import org.jxmpp.jid.Jid;
import org.jxmpp.jid.impl.JidCreate;
import org.jxmpp.jid.parts.Resourcepart;

public class HttpFileUploadManagerTest extends SmackTestSuite {

    private static final Jid UNRESPONSIVE_SERVICE = JidCreate.fromOrThrowUnchecked("unresponsive.example.org");
    private static final Jid UPLOAD_SERVICE = JidCreate.fromOrThrowUnchecked("upload.example.org");

    private static final int REPLY_TIMEOUT = 1000;

    /**
     * A connection to a server with two services: one which never responds, followed by a HTTP File Upload service.
     */
    private static final class ServerConnection extends DummyConnection {

        private ServerConnection() {
            setReplyTimeout(REPLY_TIMEOUT);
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
            IQ response;
            if (request instanceof DiscoverInfo && !UNRESPONSIVE_SERVICE.equals(request.getTo())) {
                DiscoverInfoBuilder builder = DiscoverInfo.builder(request.getStanzaId());
                if (UPLOAD_SERVICE.equals(request.getTo())) {
                    builder.addFeature(HttpFileUploadManager.NAMESPACE);
                }
                response = builder.build();
            } else if (request instanceof DiscoverItems) {
                DiscoverItems items = new DiscoverItems();
                items.addItem(new DiscoverItems.Item(UNRESPONSIVE_SERVICE));
                items.addItem(new DiscoverItems.Item(UPLOAD_SERVICE));
                response = items;
            } else if (request instanceof SlotRequest) {
                try {
                    response = new Slot(new URL("https://upload.example.org/put"),
                                    new URL("https://upload.example.org/get"));
                } catch (MalformedURLException e) {
                    throw new AssertionError(e);
                }
            } else {
                return;
            }

            response.setType(IQ.Type.result);
            response.setStanzaId(request.getStanzaId());
            response.setFrom(request.getTo());
            response.setTo(request.getFrom());
            processStanza(response);
        }
    }

    @Test
    public void discoveryDoesNotBlockLogin() throws Exception {
        DummyConnection connection = new ServerConnection();
        HttpFileUploadManager manager = HttpFileUploadManager.getInstanceFor(connection);
        connection.connect();

        long start = System.nanoTime();
        connection.login();
        long loginMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertTrue(loginMillis < REPLY_TIMEOUT, "login() took " + loginMillis + " ms");

        // The service is still discovered, just not while login() is running.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!manager.isUploadServiceDiscovered() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(manager.isUploadServiceDiscovered());
        assertEquals(UPLOAD_SERVICE, manager.getDefaultUploadService().getAddress());
    }

    @Test
    public void requestSlotDiscoversUploadService() throws Exception {
        DummyConnection connection = new ServerConnection();
        HttpFileUploadManager manager = HttpFileUploadManager.getInstanceFor(connection);
        connection.connect();
        connection.login();

        // Do not wait until the discovery started by login() finished.
        Slot slot = manager.requestSlot("file", 42);
        assertEquals("https://upload.example.org/get", slot.getGetUrl().toString());
    }
}
