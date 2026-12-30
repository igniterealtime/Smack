/*
 *
 * Copyright 2026 Florian Schmaus
 *
 * This file is part of smack-omemo-signal.
 *
 * smack-omemo-signal is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301  USA
 */
package org.jivesoftware.smackx.omemo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.packet.IQ;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.parsing.SmackParsingException;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.test.util.TestUtils;
import org.jivesoftware.smack.util.PacketParserUtils;
import org.jivesoftware.smack.util.stringencoder.Base64;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.disco.packet.DiscoverInfo;
import org.jivesoftware.smackx.omemo.element.OmemoBundleElement_VAxolotl;
import org.jivesoftware.smackx.omemo.element.OmemoElement;
import org.jivesoftware.smackx.omemo.exceptions.CannotEstablishOmemoSessionException;
import org.jivesoftware.smackx.omemo.exceptions.CorruptedOmemoKeyException;
import org.jivesoftware.smackx.omemo.exceptions.CryptoFailedException;
import org.jivesoftware.smackx.omemo.exceptions.NoRawSessionException;
import org.jivesoftware.smackx.omemo.internal.CipherAndAuthTag;
import org.jivesoftware.smackx.omemo.internal.OmemoCachedDeviceList;
import org.jivesoftware.smackx.omemo.internal.OmemoDevice;
import org.jivesoftware.smackx.omemo.provider.OmemoVAxolotlProvider;
import org.jivesoftware.smackx.omemo.signal.SignalOmemoKeyUtil;
import org.jivesoftware.smackx.omemo.signal.SignalOmemoService;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.jxmpp.JxmppContext;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.JidTestUtil;
import org.whispersystems.libsignal.IdentityKeyPair;

/**
 * Test that malformed data of other entities is reported using the exceptions which are declared for it.
 */
public class SignalOmemoMalformedDataTest extends SmackTestSuite {

    private static final Logger LOGGER = Logger.getLogger(SignalOmemoMalformedDataTest.class.getName());

    private static final int DEVICE_ID = 1337;
    private static final BareJid CONTACT = JidTestUtil.BARE_JID_1;
    private static final OmemoDevice CONTACTS_DEVICE = new OmemoDevice(CONTACT, 1009);
    private static final String INVALID_BASE64 = "!!!";

    private final SignalOmemoKeyUtil keyUtil = new SignalOmemoKeyUtil();

    private PubSubConnection connection;
    private OmemoManager manager;
    private boolean serviceRegistered;

    @Before
    public void setUp() throws SmackException, IOException, XMPPException, InterruptedException {
        if (!OmemoService.isServiceRegistered()) {
            SignalOmemoService.acknowledgeLicense();
            SignalOmemoService.setup();
            serviceRegistered = true;
        }
        connection = new PubSubConnection();
        connection.connect();
        connection.login();
        manager = OmemoManager.getInstanceFor(connection, DEVICE_ID);
        // Creates the default store if there is none.
        OmemoService.getInstance().getOmemoStoreBackend();
    }

    @After
    public void tearDown() {
        // Other tests register the service themselves.
        if (serviceRegistered) {
            OmemoService.resetInstance();
        }
    }

    @Test
    public void malformedMessageKeyTest() throws XmlPullParserException, IOException, SmackParsingException,
            SmackException, CorruptedOmemoKeyException {
        for (String key : new String[] { INVALID_BASE64, "" }) {
            assertThrows(key, CryptoFailedException.class, () -> manager.decrypt(CONTACT, createElement(key)));
        }

        for (int length = 1; length < 100; length++) {
            byte[] data = new byte[length];
            for (int i = 0; i < length; i++) {
                data[i] = (byte) (0x33 + i);
            }
            OmemoElement element = createElement(Base64.encodeToString(data));
            try {
                manager.decrypt(CONTACT, element);
                fail("Decrypted a malformed key with " + length + " bytes");
            } catch (CryptoFailedException | NoRawSessionException e) {
                // Expected, both are declared for a message that can not be decrypted.
                LOGGER.log(Level.FINE, "Malformed key was rejected", e);
            }
        }
    }

    private static OmemoElement createElement(String key) throws XmlPullParserException, IOException, SmackParsingException {
        return new OmemoVAxolotlProvider().parse(TestUtils.getParser(
                "<encrypted xmlns='eu.siacs.conversations.axolotl'><header sid='1009'><key rid='" + DEVICE_ID + "'>" + key
                + "</key><iv>sN0amy4e2NBrlb4G/OjNIQ==</iv></header><payload>4xVUAeg4M0Mhk+5n3YG1x12Dw/cYTc0Z</payload></encrypted>"));
    }

    @Test
    public void malformedInitializationVectorTest() throws XmlPullParserException, IOException, SmackParsingException {
        OmemoElement element = new OmemoVAxolotlProvider().parse(TestUtils.getParser(
                "<encrypted xmlns='eu.siacs.conversations.axolotl'><header sid='1009'><iv>" + INVALID_BASE64
                + "</iv></header><payload>4xVUAeg4M0Mhk+5n3YG1x12Dw/cYTc0Z</payload></encrypted>"));
        CipherAndAuthTag cipherAndAuthTag = new CipherAndAuthTag(new byte[16], element.getHeader().getIv(), new byte[16],
                false);

        assertThrows(CryptoFailedException.class, () -> OmemoRatchet.decryptMessageElement(element, cipherAndAuthTag));
    }

    @Test
    public void malformedBundleTest() throws CorruptedOmemoKeyException {
        IdentityKeyPair identityKeyPair = keyUtil.generateOmemoIdentityKeyPair();
        String key = Base64.encodeToString(identityKeyPair.getPublicKey().serialize());
        String signature = Base64.encodeToString(new byte[64]);

        Map<Integer, String> preKeys = new HashMap<>();
        preKeys.put(1, INVALID_BASE64);
        preKeys.put(2, key);
        // An invalid preKey does not affect the others.
        assertEquals(Collections.singleton(2), keyUtil.BUNDLE.bundles(
                new OmemoBundleElement_VAxolotl(1, key, signature, key, preKeys), CONTACTS_DEVICE).keySet());

        assertCorrupted(new OmemoBundleElement_VAxolotl(1, INVALID_BASE64, signature, key, preKeys));
        assertCorrupted(new OmemoBundleElement_VAxolotl(1, key, INVALID_BASE64, key, preKeys));
        assertCorrupted(new OmemoBundleElement_VAxolotl(1, key, signature, INVALID_BASE64, preKeys));
        preKeys.remove(2);
        assertCorrupted(new OmemoBundleElement_VAxolotl(1, key, signature, key, preKeys));
    }

    private void assertCorrupted(OmemoBundleElement_VAxolotl bundle) {
        assertThrows(CorruptedOmemoKeyException.class, () -> keyUtil.BUNDLE.bundles(bundle, CONTACTS_DEVICE));
    }

    @Test
    public void missingBundleTest() {
        assertCannotEstablishSession("");
        assertCannotEstablishSession("<item id='current'/>");
        assertCannotEstablishSession("<item id='current'><foo xmlns='urn:example:unknown'/></item>");
        assertCannotEstablishSession("<item id='current'><list xmlns='eu.siacs.conversations.axolotl'><device id='1'/></list></item>");
    }

    private void assertCannotEstablishSession(String items) {
        connection.items = items;
        assertThrows(items, CannotEstablishOmemoSessionException.class, () -> OmemoService.getInstance()
                .buildFreshSessionWithDevice(connection, manager.getOwnDevice(), CONTACTS_DEVICE));
    }

    @Test
    public void malformedDeviceListTest() throws SmackException, XMPPException, InterruptedException, IOException {
        connection.items = "<item id='current'><list xmlns='eu.siacs.conversations.axolotl'><device id='1009'/></list></item>";
        assertEquals(Collections.singleton(1009), refreshDeviceList().getActiveDevices());

        for (String items : new String[] { "<item id='current'/>", "<foo xmlns='urn:example:unknown'/>",
                "<item id='current'><foo xmlns='urn:example:unknown'/></item>" }) {
            connection.items = items;
            assertThrows(items, IOException.class, () -> refreshDeviceList());
            // The devices that are already known are kept.
            assertEquals(Collections.singleton(1009), OmemoService.getInstance().getOmemoStoreBackend()
                    .loadCachedDeviceList(manager.getOwnDevice(), CONTACT).getActiveDevices());
        }

        connection.items = "";
        assertEquals(Collections.emptySet(), refreshDeviceList().getActiveDevices());
    }

    private OmemoCachedDeviceList refreshDeviceList()
            throws SmackException, XMPPException, InterruptedException, IOException {
        return OmemoService.getInstance().refreshDeviceList(connection, manager.getOwnDevice(), CONTACT);
    }

    @Test
    public void keyTransportMessageWithoutInitializationVectorTest() {
        assertNull(new OmemoMessage.Received(null, new byte[16], null, null, null, CONTACTS_DEVICE, false).getIv());
    }

    /**
     * A connection to a PubSub service, where every node has the same items.
     */
    private static final class PubSubConnection extends DummyConnection {

        private String items = "";

        @Override
        protected void sendInternal(TopLevelStreamElement element) {
            if (!(element instanceof IQ) || !((IQ) element).isRequestIQ()) {
                return;
            }

            IQ request = (IQ) element;
            String result;
            if (request instanceof DiscoverInfo) {
                result = "<query xmlns='http://jabber.org/protocol/disco#info'><identity category='pubsub' type='leaf'/></query>";
            } else {
                result = "<pubsub xmlns='http://jabber.org/protocol/pubsub'><items node='node'>" + items + "</items></pubsub>";
            }
            String response = "<iq xmlns='jabber:client' type='result' id='" + request.getStanzaId() + "' from='"
                    + request.getTo() + "' to='" + getUser() + "'>" + result + "</iq>";
            try {
                processStanza(PacketParserUtils.parseStanza(PacketParserUtils.getParserFor(response), XmlEnvironment.EMPTY,
                        JxmppContext.getDefaultContext()));
            } catch (XmlPullParserException | IOException | SmackParsingException e) {
                throw new AssertionError(e);
            }
        }
    }
}
