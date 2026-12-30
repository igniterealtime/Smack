/*
 *
 * Copyright 2018 Paul Schaub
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
package org.jivesoftware.smackx.omemo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeoutException;

import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.StanzaCollector;
import org.jivesoftware.smack.XMPPConnection;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.filter.StanzaIdFilter;
import org.jivesoftware.smack.packet.Message;

import org.jivesoftware.smackx.mam.MamManager;
import org.jivesoftware.smackx.mam.element.MamPrefsIQ;
import org.jivesoftware.smackx.omemo.exceptions.CryptoFailedException;
import org.jivesoftware.smackx.omemo.exceptions.UndecidedOmemoIdentityException;
import org.jivesoftware.smackx.omemo.util.MessageOrOmemoMessage;

import org.igniterealtime.smack.inttest.SmackIntegrationTestEnvironment;
import org.igniterealtime.smack.inttest.TestNotPossibleException;
import org.igniterealtime.smack.inttest.annotations.SmackIntegrationTest;
import org.igniterealtime.smack.inttest.annotations.SpecificationReference;

/**
 * This test sends a message from Alice to Bob, while Bob has automatic decryption disabled.
 * Then Bob fetches his Mam archive and decrypts the result. The archive may also contain messages of other tests, which
 * used the same accounts but other OMEMO devices. Bob can not decrypt those, hence the test only looks at the message
 * that it sent.
 */
@SpecificationReference(document = "XEP-0384", version = "0.3.0")
public class OmemoMamDecryptionTest extends AbstractTwoUsersOmemoIntegrationTest {

    private static final int MAM_PAGE_SIZE = 20;

    public OmemoMamDecryptionTest(SmackIntegrationTestEnvironment environment)
            throws XMPPException.XMPPErrorException, SmackException.NotConnectedException, InterruptedException,
            SmackException.NoResponseException, TestNotPossibleException {
        super(environment);
        MamManager bobsMamManager = MamManager.getInstanceFor(conTwo);
        if (!bobsMamManager.isSupported()) {
            throw new TestNotPossibleException("Test is not possible, because MAM is not supported on the server.");
        }
    }

    @SmackIntegrationTest
    public void mamDecryptionTest() throws XMPPException.XMPPErrorException, SmackException.NotLoggedInException,
            SmackException.NotConnectedException, InterruptedException, SmackException.NoResponseException,
            CryptoFailedException, UndecidedOmemoIdentityException, IOException, TimeoutException {
        // Make sure, Bobs server stores messages in the archive
        MamManager bobsMamManager = MamManager.getInstanceFor(bob.getConnection());
        bobsMamManager.enableMamForAllMessages();
        bobsMamManager.setDefaultBehavior(MamPrefsIQ.DefaultBehavior.always);

        // Prevent bob from automatically decrypting MAM messages.
        bob.stopStanzaAndPEPListeners();

        String body = "This message will be stored in MAM!";
        OmemoMessage.Sent encrypted = alice.encrypt(bob.getOwnJid(), body);

        XMPPConnection alicesConnection = alice.getConnection();
        Message message = encrypted.buildMessage(alicesConnection.getStanzaFactory().buildMessageStanza(), bob.getOwnJid());
        String stanzaId = message.getStanzaId();

        try (StanzaCollector collector = bob.getConnection().createStanzaCollector(new StanzaIdFilter(stanzaId))) {
            alicesConnection.sendStanza(message);
            collector.nextResultOrThrow(timeout);
        }

        // Query the most recent messages, as the archive may contain more messages than the server returns at once.
        MamManager.MamQueryArgs mamQueryArgs = MamManager.MamQueryArgs.builder()
                .limitResultsToJid(alice.getOwnJid())
                .setResultPageSizeTo(MAM_PAGE_SIZE)
                .queryLastPage()
                .build();
        MamManager.MamQuery query = queryArchiveUntilMessageFound(bobsMamManager, mamQueryArgs, stanzaId);

        List<MessageOrOmemoMessage> decryptedMamQuery = bob.decryptMamQueryResult(query);

        // The result has one entry for every message of the query, also for those that could not be decrypted.
        assertEquals(query.getMessageCount(), decryptedMamQuery.size(), "Unexpected decrypted message count in MAM query result of " + bob.getConnection().getUser());
        MessageOrOmemoMessage decrypted = decryptedMamQuery.get(indexOf(stanzaId, query.getMessages()));
        assertTrue(decrypted.isOmemoMessage(),
            "Expected the message with the ID " + stanzaId + " retrieved via a MAM query by " + bob.getConnection().getUser() + " to be decrypted (but it was not).");
        assertEquals(body, decrypted.getOmemoMessage().getBody(),
            "Expected decrypted body of message retrieved via a MAM query to be equal to the original body that was sent (but it was not).");
    }

    /**
     * Query the archive until the result contains the given message, as the server may deliver a message before it can be
     * found in the archive.
     */
    private MamManager.MamQuery queryArchiveUntilMessageFound(MamManager mamManager, MamManager.MamQueryArgs mamQueryArgs, String stanzaId)
            throws XMPPException.XMPPErrorException, SmackException.NotLoggedInException, SmackException.NotConnectedException,
            InterruptedException, SmackException.NoResponseException, TimeoutException {
        final long deadline = System.currentTimeMillis() + timeout;
        do {
            MamManager.MamQuery query = mamManager.queryArchive(mamQueryArgs);
            if (indexOf(stanzaId, query.getMessages()) >= 0) {
                return query;
            }
            Thread.sleep(100);
        } while (System.currentTimeMillis() <= deadline);
        throw new TimeoutException("The message with the ID " + stanzaId + " did not show up in the archive within " + timeout + " ms.");
    }

    private static int indexOf(String stanzaId, List<Message> messages) {
        for (int i = 0; i < messages.size(); i++) {
            if (stanzaId.equals(messages.get(i).getStanzaId())) {
                return i;
            }
        }
        return -1;
    }
}
