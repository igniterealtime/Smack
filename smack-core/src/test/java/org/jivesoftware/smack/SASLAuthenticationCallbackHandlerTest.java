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
package org.jivesoftware.smack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;

import org.jivesoftware.smack.SmackException.NoResponseException;
import org.jivesoftware.smack.packet.Mechanisms;
import org.jivesoftware.smack.sasl.packet.SaslNonza.AuthMechanism;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.junit.jupiter.api.Test;
import org.jxmpp.stringprep.XmppStringprepException;

public class SASLAuthenticationCallbackHandlerTest extends SmackTestSuite {

    /**
     * SCRAM does not support callback handlers, and does not need one as there is a password.
     *
     * @throws XmppStringprepException if the provided string is invalid.
     */
    @SuppressWarnings("deprecation")
    @Test
    public void callbackHandlerIsNotUsedIfThereIsAPassword() throws XmppStringprepException {
        DummyConnection connection = new DummyConnection(DummyConnection.getDummyConfigurationBuilder()
                        .setXmppDomain("example.org")
                        .setUsernameAndPassword("user", "pencil")
                        .setCallbackHandler(callbacks -> {
                            throw new AssertionError("The callback handler must not be used");
                        })
                        .build());
        connection.addStreamFeature(new Mechanisms(Arrays.asList("SCRAM-SHA-1", "PLAIN")));
        // There is no server that would answer.
        connection.setReplyTimeout(1);

        SASLAuthentication saslAuthentication = new SASLAuthentication(connection, connection.getConfiguration());
        assertThrows(NoResponseException.class, () -> saslAuthentication.authenticate("user", "pencil", null, null));

        AuthMechanism auth = connection.getSentPacket();
        assertEquals("SCRAM-SHA-1", auth.getMechanism());
    }
}
