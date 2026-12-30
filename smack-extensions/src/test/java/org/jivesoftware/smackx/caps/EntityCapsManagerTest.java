/*
 *
 * Copyright the original author or authors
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
package org.jivesoftware.smackx.caps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.jivesoftware.smack.AbstractXMPPConnection;
import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.SmackException.NotConnectedException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.packet.IQ;
import org.jivesoftware.smack.packet.Presence;
import org.jivesoftware.smack.packet.Stanza;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.StringUtils;
import org.jivesoftware.smack.util.stringencoder.Base32;
import org.jivesoftware.smack.util.stringencoder.StringEncoder;

import org.jivesoftware.smackx.caps.cache.EntityCapsPersistentCache;
import org.jivesoftware.smackx.caps.cache.SimpleDirectoryPersistentCache;
import org.jivesoftware.smackx.caps.packet.CapsExtension;
import org.jivesoftware.smackx.disco.ServiceDiscoveryManager;
import org.jivesoftware.smackx.disco.packet.DiscoverInfo;
import org.jivesoftware.smackx.disco.packet.DiscoverInfoBuilder;
import org.jivesoftware.smackx.xdata.FormField;
import org.jivesoftware.smackx.xdata.TextMultiFormField;
import org.jivesoftware.smackx.xdata.TextSingleFormField;
import org.jivesoftware.smackx.xdata.packet.DataForm;

import org.junit.jupiter.api.Test;
import org.jxmpp.jid.impl.JidCreate;
import org.jxmpp.jid.parts.Resourcepart;
import org.jxmpp.stringprep.XmppStringprepException;


public class EntityCapsManagerTest extends SmackTestSuite {

    /**
     * <a href="https://xmpp.org/extensions/xep-0115.html#ver-gen-simple">XEP-
     * 0115 Simple Generation Example</a>.
     * @throws XmppStringprepException if the provided string is invalid.
     */
    @Test
    public void testSimpleGenerationExample() throws XmppStringprepException {
        DiscoverInfo di = createSimpleSamplePacket();

        CapsVersionAndHash versionAndHash = EntityCapsManager.generateVerificationString(di, StringUtils.SHA1);
        assertEquals("QgayPKawpkPSDYmwT/WM94uAlu0=", versionAndHash.version);
    }

    @Test
    public void entityCapsCanBeDisabled() throws NotConnectedException, InterruptedException {
        DummyConnection connection = DummyConnection.newConnectedDummyConnection();
        EntityCapsManager entityCapsManager = EntityCapsManager.getInstanceFor(connection);
        awaitCapsVersion(entityCapsManager);
        assertTrue(sentPresenceHasCaps(connection));

        // Must not have an effect, as they are enabled by default.
        entityCapsManager.enableEntityCaps();
        assertTrue(sentPresenceHasCaps(connection));

        entityCapsManager.disableEntityCaps();
        assertFalse(sentPresenceHasCaps(connection));

        entityCapsManager.enableEntityCaps();
        assertTrue(sentPresenceHasCaps(connection));
    }

    /**
     * If the entity caps are disabled, then Smack sends the last presence again. It must not contain the caps it had at that
     * time. Afterwards there are no caps which could be announced, so new features do not cause a presence.
     *
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws IOException if an I/O error occurred.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws InterruptedException if the thread was interrupted.
     */
    @Test
    public void presenceIsSentAgainWithoutCapsIfEntityCapsAreDisabled()
                    throws SmackException, IOException, XMPPException, InterruptedException {
        TestConnection connection = new TestConnection();
        connection.connect();
        connection.login();
        EntityCapsManager entityCapsManager = EntityCapsManager.getInstanceFor(connection);
        ServiceDiscoveryManager serviceDiscoveryManager = ServiceDiscoveryManager.getInstanceFor(connection);

        Presence presence = sendPresenceAndAwaitThatItIsSentAgain(connection);
        assertNotNull(CapsExtension.from(presence));

        entityCapsManager.disableEntityCaps();
        do {
            presence = connection.pollSentPresence(10);
            assertNotNull(presence);
            // There may still be presences which were sent before.
        } while (CapsExtension.from(presence) != null);

        // There is nothing to announce any more. ServiceDiscoveryManager is notified about the presence without caps
        // asynchronously, and may therefore still send the presence for the first new features.
        int feature = 0;
        do {
            assertTrue(feature < 10, "Presence sent for every new feature while entity caps are disabled");
            serviceDiscoveryManager.addFeature("another-feature-" + feature++);
            presence = connection.pollSentPresence(1);
            assertTrue(presence == null || CapsExtension.from(presence) == null);
        } while (presence != null);

        // Enabling them again has to be announced.
        entityCapsManager.enableEntityCaps();
        presence = connection.pollSentPresence(10);
        assertNotNull(presence);
        assertNotNull(CapsExtension.from(presence));
    }

    /**
     * The entity caps must be available without the need for a further change of the features.
     *
     * @throws InterruptedException if the thread was interrupted.
     */
    @Test
    public void entityCapsAreCalculatedAfterCreation() throws InterruptedException {
        TestConnection connection = new TestConnection();
        EntityCapsManager entityCapsManager = EntityCapsManager.getInstanceFor(connection);
        assertTrue(entityCapsManager.entityCapsEnabled());

        awaitCapsVersion(entityCapsManager);

        List<String> features = ServiceDiscoveryManager.getInstanceFor(connection).getFeatures();
        assertTrue(features.contains(EntityCapsManager.NAMESPACE));
    }

    @Test
    public void presenceIsOnlySentAgainIfCapabilitiesChange()
                    throws SmackException, IOException, XMPPException, InterruptedException {
        TestConnection connection = new TestConnection();
        connection.connect();
        connection.login();
        EntityCapsManager entityCapsManager = EntityCapsManager.getInstanceFor(connection);
        ServiceDiscoveryManager serviceDiscoveryManager = ServiceDiscoveryManager.getInstanceFor(connection);

        DiscoverInfo.Identity identity = new DiscoverInfo.Identity("client", "Test", "bot");
        serviceDiscoveryManager.addIdentity(identity);
        serviceDiscoveryManager.addFeature("present-feature");
        Presence presence = sendPresenceAndAwaitThatItIsSentAgain(connection);
        String ver = CapsExtension.from(presence).getVer();
        int renewEntityCapsRequested = serviceDiscoveryManager.getStats().renewEntityCapsRequested;

        serviceDiscoveryManager.addFeature("present-feature");
        serviceDiscoveryManager.removeFeature("unknown-feature");
        serviceDiscoveryManager.addIdentity(new DiscoverInfo.Identity("client", "Test", "bot"));
        serviceDiscoveryManager.removeIdentity(new DiscoverInfo.Identity("client", "Unknown", "bot"));
        serviceDiscoveryManager.setIdentity(serviceDiscoveryManager.getIdentity());
        assertEquals(renewEntityCapsRequested, serviceDiscoveryManager.getStats().renewEntityCapsRequested);
        assertNull(connection.pollSentPresence(1));

        serviceDiscoveryManager.addFeature("new-feature");
        presence = connection.pollSentPresence(10);
        assertNotNull(presence);
        String newVer = CapsExtension.from(presence).getVer();
        assertNotEquals(ver, newVer);
        assertEquals(entityCapsManager.getCapsVersionAndHash().version, newVer);
        assertNull(connection.pollSentPresence(1));

        assertTrue(serviceDiscoveryManager.removeIdentity(identity));
        assertNotNull(connection.pollSentPresence(10));
    }

    /**
     * The first calculation of the entity caps is delayed. A presence that is sent before it was performed must contain them
     * nevertheless.
     *
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws IOException if an I/O error occurred.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws InterruptedException if the thread was interrupted.
     */
    @Test
    public void presenceSentBeforeFirstCalculationHasCaps()
                    throws SmackException, IOException, XMPPException, InterruptedException {
        TestConnection connection = new TestConnection();
        connection.connect();
        connection.login();
        assertTrue(EntityCapsManager.getInstanceFor(connection).entityCapsEnabled());
        ServiceDiscoveryManager serviceDiscoveryManager = ServiceDiscoveryManager.getInstanceFor(connection);
        CapsExtension caps;
        // Holding the monitor prevents that the scheduled calculation obtains the features.
        synchronized (serviceDiscoveryManager) {
            connection.sendStanza(StanzaBuilder.buildPresence().build());
            Presence presence = connection.pollSentPresence(10);
            assertNotNull(presence);
            caps = CapsExtension.from(presence);
            assertNotNull(caps);
        }

        // Others can ask for the features right away.
        DiscoverInfo request = DiscoverInfo.builder("disco-id")
                        .ofType(IQ.Type.get)
                        .setNode(caps.getNode() + '#' + caps.getVer())
                        .build();
        connection.receive(request);
        DiscoverInfo response = connection.sentDiscoverInfos.poll(10, TimeUnit.SECONDS);
        assertNotNull(response);
        assertEquals(IQ.Type.result, response.getType());
        assertTrue(EntityCapsManager.verifyDiscoverInfoVersion(caps.getVer(), caps.getHash(), response));
    }

    private static void awaitCapsVersion(EntityCapsManager entityCapsManager) throws InterruptedException {
        // The version is calculated asynchronously.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (entityCapsManager.getCapsVersionAndHash() == null) {
            assertTrue(System.nanoTime() < deadline, "No entity caps version");
            Thread.sleep(5);
        }
    }

    private static Presence sendPresenceAndAwaitThatItIsSentAgain(TestConnection connection)
                    throws NotConnectedException, InterruptedException {
        awaitCapsVersion(EntityCapsManager.getInstanceFor(connection));

        String status = "status-" + System.nanoTime();
        connection.sendStanza(StanzaBuilder.buildPresence().setStatus(status).build());
        Presence presence;
        do {
            presence = connection.pollSentPresence(10);
            assertNotNull(presence);
            // Skip the presence sent by login().
        } while (!status.equals(presence.getStatus()));

        // The sending listeners are invoked asynchronously. Hence, wait until ServiceDiscoveryManager got the presence, in
        // which case it sends it again if there is a new feature.
        ServiceDiscoveryManager serviceDiscoveryManager = ServiceDiscoveryManager.getInstanceFor(connection);
        int feature = 0;
        do {
            serviceDiscoveryManager.addFeature("feature-" + feature++);
            presence = connection.pollSentPresence(1);
        } while (presence == null);

        // Return the last one, if this took so long that the presence was sent for more than one of the features.
        Presence nextPresence;
        while ((nextPresence = connection.pollSentPresence(1)) != null) {
            presence = nextPresence;
        }
        return presence;
    }

    private static boolean sentPresenceHasCaps(DummyConnection connection)
                    throws NotConnectedException, InterruptedException {
        // Smack sends presences on its own, if the features change.
        Presence presence = StanzaBuilder.buildPresence().setStatus("status-" + System.nanoTime()).build();
        connection.sendStanza(presence);
        while (true) {
            TopLevelStreamElement element = connection.getSentPacket();
            if (element instanceof Presence && presence.getStatus().equals(((Presence) element).getStatus())) {
                return CapsExtension.from((Presence) element) != null;
            }
        }
    }

    /**
     * Asserts that the order in which data forms are present in the disco/info does not affect the calculated
     * verification string, as the XEP mandates that these are ordered by FORM_TYPE (i.e., by the XML character data of
     * the <value/> element).
     * @throws XmppStringprepException if the provided string is invalid.
     */
    @Test
    public void testReversedDataFormOrder() throws XmppStringprepException {
        final DiscoverInfoBuilder builderA = createSimpleSampleBuilder();
        builderA.addExtension(createSampleServerInfoDataForm()); // This works, as the underlying MultiMap maintains insertion-order.
        builderA.addExtension(createSampleSoftwareInfoDataForm());

        final DiscoverInfoBuilder builderB = createSimpleSampleBuilder();
        builderB.addExtension(createSampleSoftwareInfoDataForm());
        builderB.addExtension(createSampleServerInfoDataForm());

        CapsVersionAndHash versionAndHashA = EntityCapsManager.generateVerificationString(builderA.build(), StringUtils.SHA1);
        CapsVersionAndHash versionAndHashB = EntityCapsManager.generateVerificationString(builderB.build(), StringUtils.SHA1);

        assertEquals(versionAndHashA.version, versionAndHashB.version);
    }

    /**
     * <a href="http://xmpp.org/extensions/xep-0115.html#ver-gen-complex">XEP-
     * 0115 Complex Generation Example</a>.
     * @throws XmppStringprepException if the provided string is invalid.
     */
    @Test
    public void testComplexGenerationExample() throws XmppStringprepException {
        DiscoverInfo di = createComplexSamplePacket();

        CapsVersionAndHash versionAndHash = EntityCapsManager.generateVerificationString(di, StringUtils.SHA1);
        assertEquals("q07IKJEyjvHSyhy//CH0CxmKi8w=", versionAndHash.version);
    }

    @Test
    public void testSimpleDirectoryCacheBase32() throws IOException {
        EntityCapsManager.persistentCache = null;
        testSimpleDirectoryCache(Base32.getStringEncoder());
    }

    @Test
    public void testVerificationDuplicateFeatures() throws XmppStringprepException {
        DiscoverInfo di = createMalformedDiscoverInfo();
        assertTrue(di.containsDuplicateFeatures());
    }

    @Test
    public void testVerificationDuplicateIdentities() throws XmppStringprepException {
        DiscoverInfo di = createMalformedDiscoverInfo();
        assertTrue(di.containsDuplicateIdentities());
    }

    @SuppressWarnings("UnusedVariable")
    private static void testSimpleDirectoryCache(StringEncoder<String> stringEncoder) throws IOException {

        EntityCapsPersistentCache cache = new SimpleDirectoryPersistentCache(createTempDirectory());
        EntityCapsManager.setPersistentCache(cache);

        DiscoverInfo di = createComplexSamplePacket();
        CapsVersionAndHash versionAndHash = EntityCapsManager.generateVerificationString(di, StringUtils.SHA1);
        String nodeVer = di.getNode() + "#" + versionAndHash.version;

        // Save the data in EntityCapsManager
        EntityCapsManager.addDiscoverInfoByNode(nodeVer, di);

        // Lose all the data
        EntityCapsManager.clearMemoryCache();

        DiscoverInfo restored_di = EntityCapsManager.getDiscoveryInfoByNodeVer(nodeVer);
        assertNotNull(restored_di);
        assertEquals(di.toXML().toString(), restored_di.toXML().toString());
    }

    private static DataForm createSampleSoftwareInfoDataForm() {
        DataForm.Builder df = DataForm.builder(DataForm.Type.result);

        {
            TextSingleFormField.Builder ff = FormField.builder("os");
            ff.setValue("Mac");
            df.addField(ff.build());
        }

        {
            TextSingleFormField.Builder ff = FormField.hiddenBuilder("FORM_TYPE");
            ff.setValue("urn:xmpp:dataforms:softwareinfo");
            df.addField(ff.build());
        }

        {
            TextMultiFormField.Builder ff = FormField.textMultiBuilder("ip_version");
            ff.addValue("ipv4");
            ff.addValue("ipv6");
            df.addField(ff.build());
        }

        {
            TextSingleFormField.Builder ff = FormField.builder("os_version");
            ff.setValue("10.5.1");
            df.addField(ff.build());
        }

        {
            TextSingleFormField.Builder ff = FormField.builder("software");
            ff.setValue("Psi");
            df.addField(ff.build());
        }

        {
            TextSingleFormField.Builder ff = FormField.builder("software_version");
            ff.setValue("0.11");
            df.addField(ff.build());
        }

        return df.build();
    }

    private static DataForm createSampleServerInfoDataForm() {
        DataForm.Builder df = DataForm.builder(DataForm.Type.result);

        {
            TextMultiFormField.Builder ff = FormField.textMultiBuilder("admin-addresses");
            ff.addValue("xmpp:admin@example.org");
            ff.addValue("mailto:admin@example.com");
            df.addField(ff.build());
        }

        {
            TextSingleFormField.Builder ff = FormField.hiddenBuilder("FORM_TYPE");
            ff.setValue("http://jabber.org/network/serverinfo");
            df.addField(ff.build());
        }

        return df.build();
    }

    private static DiscoverInfoBuilder createSimpleSampleBuilder() throws XmppStringprepException {
        DiscoverInfoBuilder di = DiscoverInfo.builder("disco1");
        di.ofType(IQ.Type.result);

        di.addIdentity(new DiscoverInfo.Identity("client", "Exodus 0.9.1", "pc"));
        di.addFeature("http://jabber.org/protocol/disco#info");
        di.addFeature("http://jabber.org/protocol/disco#items");
        di.addFeature("http://jabber.org/protocol/muc");
        di.addFeature("http://jabber.org/protocol/caps");

        return di;
    }
    private static DiscoverInfo createSimpleSamplePacket() throws XmppStringprepException {
        return createSimpleSampleBuilder().build();
    }

    private static DiscoverInfo createComplexSamplePacket() throws XmppStringprepException {
        DiscoverInfoBuilder di = DiscoverInfo.builder("disco1");
        di.from(JidCreate.from("benvolio@capulet.lit/230193"));
        di.to(JidCreate.from("juliet@capulet.lit/chamber"));
        di.ofType(IQ.Type.result);

        Collection<DiscoverInfo.Identity> identities = new ArrayList<DiscoverInfo.Identity>();
        DiscoverInfo.Identity i = new DiscoverInfo.Identity("client", "pc", "Psi 0.11", "en");
        identities.add(i);
        i = new DiscoverInfo.Identity("client", "pc", "Ψ 0.11", "el");
        identities.add(i);
        di.addIdentities(identities);

        di.addFeature("http://jabber.org/protocol/disco#items");
        di.addFeature(EntityCapsManager.NAMESPACE);
        di.addFeature("http://jabber.org/protocol/muc");
        di.addFeature("http://jabber.org/protocol/disco#info");

        DataForm softwareInfoDataForm = createSampleSoftwareInfoDataForm();
        di.addExtension(softwareInfoDataForm);
        return di.build();
    }

    private static DiscoverInfo createMalformedDiscoverInfo() throws XmppStringprepException {
        DiscoverInfoBuilder di = DiscoverInfo.builder("disco1");
        di.from("benvolio@capulet.lit/230193");
        di.to(")juliet@capulet.lit/chamber");
        di.ofType(IQ.Type.result);

        Collection<DiscoverInfo.Identity> identities = new ArrayList<DiscoverInfo.Identity>();
        DiscoverInfo.Identity i = new DiscoverInfo.Identity("client", "pc", "Psi 0.11", "en");
        identities.add(i);
        i = new DiscoverInfo.Identity("client", "pc", "Ψ 0.11", "el");
        identities.add(i);
        di.addIdentities(identities);
        // Failure 1: Duplicate identities
        i = new DiscoverInfo.Identity("client", "pc", "Ψ 0.11", "el");
        identities.add(i);
        di.addIdentities(identities);

        di.addFeature("http://jabber.org/protocol/disco#items");
        di.addFeature(EntityCapsManager.NAMESPACE);
        di.addFeature("http://jabber.org/protocol/muc");
        di.addFeature("http://jabber.org/protocol/disco#info");
        // Failure 2: Duplicate features
        di.addFeature("http://jabber.org/protocol/disco#info");

        DataForm softwareInfoDataForm = createSampleSoftwareInfoDataForm();
        di.addExtension(softwareInfoDataForm);

        DiscoverInfo discoverInfo = di.buildWithoutValidiation();
        return discoverInfo;
    }

    public static File createTempDirectory() throws IOException {
        File tmp = File.createTempFile("entity", "caps");
        tmp.delete();
        tmp.mkdir();
        return tmp;
    }

    /**
     * Like the real connections, and unlike {@link DummyConnection}, this connection notifies the connection creation
     * listeners only once, and invokes the sending listeners.
     */
    private static final class TestConnection extends AbstractXMPPConnection {

        private final BlockingQueue<Presence> sentPresences = new LinkedBlockingQueue<>();

        private final BlockingQueue<DiscoverInfo> sentDiscoverInfos = new LinkedBlockingQueue<>();

        private TestConnection() {
            super(DummyConnection.getDummyConfigurationBuilder().build());
        }

        private void receive(Stanza stanza) {
            invokeStanzaCollectorsAndNotifyRecvListeners(stanza);
        }

        private Presence pollSentPresence(int timeoutSeconds) throws InterruptedException {
            return sentPresences.poll(timeoutSeconds, TimeUnit.SECONDS);
        }

        @Override
        protected void sendInternal(TopLevelStreamElement element) {
            if (element instanceof Presence) {
                sentPresences.add((Presence) element);
            } else if (element instanceof DiscoverInfo) {
                sentDiscoverInfos.add((DiscoverInfo) element);
            }
            firePacketSendingListeners(element);
        }

        @Override
        protected void sendNonBlockingInternal(TopLevelStreamElement element) {
            sendInternal(element);
        }

        @Override
        protected void connectInternal() {
            connected = true;
        }

        @Override
        protected void loginInternal(String username, String password, Resourcepart resource) {
            user = JidCreate.entityFullFromOrThrowUnchecked("dummy@example.org/Test");
            authenticated = true;
        }

        @Override
        protected void shutdown() {
            instantShutdown();
        }

        @Override
        public void instantShutdown() {
            authenticated = false;
            connected = false;
        }

        @Override
        public boolean isSecureConnection() {
            return false;
        }

        @Override
        public boolean isUsingCompression() {
            return false;
        }

        @Override
        public InetAddress getLocalAddress() {
            return null;
        }
    }

}
