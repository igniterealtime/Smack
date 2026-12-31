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
package org.jivesoftware.smack.sasl.javax;

import static org.junit.jupiter.api.Assertions.assertThrows;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.SmackException.SmackSaslException;
import org.jivesoftware.smack.sasl.SASLMechanism;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.junit.jupiter.api.Test;
import org.jxmpp.jid.JidTestUtil;

public class SASLJavaXMechanismTest extends SmackTestSuite {

    /**
     * PLAIN consists of a single message from the client, hence the server must not send a challenge. If it does, then this
     * must not cause an unchecked exception.
     *
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws InterruptedException if the calling thread was interrupted.
     */
    @Test
    public void unexpectedChallengeIsRejected() throws SmackException, InterruptedException {
        DummyConnection connection = new DummyConnection();
        SASLMechanism mechanism = new SASLPlainMechanism().instanceForAuthentication(connection, connection.getConfiguration());
        mechanism.authenticate("user", "example.org", JidTestUtil.DOMAIN_BARE_JID_1, "password", null, null);

        assertThrows(SmackSaslException.class, () -> mechanism.challengeReceived(null, false));
    }
}
