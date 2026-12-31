/*
 *
 * Copyright 2014-2016 Florian Schmaus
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
package org.jivesoftware.smack.sasl.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.SmackException.NotConnectedException;
import org.jivesoftware.smack.SmackException.SmackSaslException;
import org.jivesoftware.smack.sasl.packet.SaslNonza.AuthMechanism;
import org.jivesoftware.smack.sasl.packet.SaslNonza.Response;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.stringencoder.Base64;

import org.junit.Test;
import org.jxmpp.jid.JidTestUtil;

public class SCRAMSHA1MechanismTest extends SmackTestSuite {

    public static final String USERNAME = "user";
    public static final String PASSWORD = "pencil";
    public static final String CLIENT_FIRST_MESSAGE = "n,,n=user,r=fyko+d2lbbFgONRv9qkxdawL";
    public static final String SERVER_FIRST_MESSAGE = "r=fyko+d2lbbFgONRv9qkxdawL3rfcNHYJY1ZVvWVs7j,s=QSXCR+Q6sek8bf92,i=4096";
    public static final String CLIENT_FINAL_MESSAGE = "c=biws,r=fyko+d2lbbFgONRv9qkxdawL3rfcNHYJY1ZVvWVs7j,p=v0X8v3Bz2T0CJGbJQyF0X+HI4Ts=";
    public static final String SERVER_FINAL_MESSAGE = "v=rmF9pqV8S7suAoZWja4dJRkFsKQ=";

    @Test
    public void testScramSha1Mechanism() throws NotConnectedException, SmackException, InterruptedException {
        exchange(SERVER_FIRST_MESSAGE, CLIENT_FINAL_MESSAGE, SERVER_FINAL_MESSAGE);
    }

    /**
     * The keys derived from the password are cached. They must not be used if the server changed the iteration count, even
     * if it kept the salt.
     */
    @Test
    public void changedIterationCountIsRespected() throws NotConnectedException, SmackException, InterruptedException {
        exchange("r=fyko+d2lbbFgONRv9qkxdawL3rfcNHYJY1ZVvWVs7j,s=QSXCR+Q6sek8bf92,i=1",
                        "c=biws,r=fyko+d2lbbFgONRv9qkxdawL3rfcNHYJY1ZVvWVs7j,p=oOYHM9v6xY2rjZbx0JQ45hHFv6E=",
                        "v=P6N4Vl84JNocmS1b12mXWu5//mY=");
        exchange(SERVER_FIRST_MESSAGE, CLIENT_FINAL_MESSAGE, SERVER_FINAL_MESSAGE);
    }

    /**
     * The server must not be able to cause an unchecked exception by sending an empty or a malformed challenge.
     *
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws InterruptedException if the calling thread was interrupted.
     */
    @Test
    public void emptyAndMalformedChallengesAreRejected() throws SmackException, InterruptedException {
        String malformedSalt = Base64.encode("r=fyko+d2lbbFgONRv9qkxdawL3rfcNHYJY1ZVvWVs7j,s=not base64!,i=4096");
        for (String challenge : new String[] { null, "=", "not base64!", malformedSalt }) {
            DummyConnection connection = new DummyConnection();
            SCRAMSHA1Mechanism mechanism = createMechanism(connection);
            mechanism.authenticate(USERNAME, "unusedFoo", JidTestUtil.DOMAIN_BARE_JID_1, PASSWORD, null, null);

            assertThrows(SmackSaslException.class, () -> mechanism.challengeReceived(challenge, false));
        }
    }

    private static SCRAMSHA1Mechanism createMechanism(DummyConnection dummyConnection) {
        return new SCRAMSHA1Mechanism() {
            @Override
            public String getRandomAscii() {
                this.connection = dummyConnection;
                return "fyko+d2lbbFgONRv9qkxdawL";
            }
        };
    }

    private static void exchange(String serverFirstMessage, String clientFinalMessage, String serverFinalMessage)
                    throws NotConnectedException, SmackException, InterruptedException {
        final DummyConnection con = new DummyConnection();
        SCRAMSHA1Mechanism mech = createMechanism(con);

        mech.authenticate(USERNAME, "unusedFoo", JidTestUtil.DOMAIN_BARE_JID_1, PASSWORD, null, null);
        AuthMechanism authMechanism = con.getSentPacket();
        assertEquals(SCRAMSHA1Mechanism.NAME, authMechanism.getMechanism());
        assertEquals(CLIENT_FIRST_MESSAGE, saslLayerString(authMechanism.getAuthenticationText()));

        mech.challengeReceived(Base64.encode(serverFirstMessage), false);
        Response response = con.getSentPacket();
        assertEquals(clientFinalMessage, saslLayerString(response.getAuthenticationText()));

        mech.challengeReceived(Base64.encode(serverFinalMessage), true);
        mech.checkIfSuccessfulOrThrow();
    }

    private static String saslLayerString(String string) {
        return Base64.decodeToString(string);
    }
}
