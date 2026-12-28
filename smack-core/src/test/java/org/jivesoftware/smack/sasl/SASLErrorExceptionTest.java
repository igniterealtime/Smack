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
package org.jivesoftware.smack.sasl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.Collections;
import java.util.Map;

import org.jivesoftware.smack.sasl.packet.AbstractSaslFailure;
import org.jivesoftware.smack.sasl.packet.Sasl2Nonza;
import org.jivesoftware.smack.sasl.packet.SaslNonza;

import org.junit.jupiter.api.Test;

public class SASLErrorExceptionTest {

    private static SASLError sasl(String condition) {
        return new SASLErrorException("PLAIN", new SaslNonza.SASLFailure(condition)).getSASLError();
    }

    private static SASLError sasl2(String condition) {
        return new SASLErrorException("PLAIN", new Sasl2Nonza.Failure(condition)).getSASLError();
    }

    @Test
    public void errorConditionIsAvailableForSaslAndSasl2() {
        assertEquals(SASLError.account_disabled, sasl("account-disabled"));
        assertEquals(SASLError.account_disabled, sasl2("account-disabled"));
    }

    @Test
    public void unknownErrorConditionIsNotAuthorized() {
        assertEquals(SASLError.not_authorized, sasl("unknown-condition"));
        assertEquals(SASLError.not_authorized, sasl2("unknown-condition"));
    }

    @Test
    public void missingErrorConditionIsNotAuthorized() {
        assertEquals(SASLError.not_authorized, sasl(null));
        assertEquals(SASLError.not_authorized, sasl2(null));
    }

    @Test
    public void failureAndTextsAreAvailableForSaslAndSasl2() {
        Map<String, String> texts = Collections.singletonMap("en", "Call for assistance");
        assertFailureAndTexts(new SaslNonza.SASLFailure("account-disabled", texts),
                        "SASLError using PLAIN: account-disabled - Call for assistance");
        assertFailureAndTexts(new Sasl2Nonza.Failure("account-disabled", texts, null),
                        "SASL2 error using PLAIN: account-disabled - Call for assistance");
    }

    private static void assertFailureAndTexts(AbstractSaslFailure failure, String expectedMessage) {
        SASLErrorException exception = new SASLErrorException("PLAIN", failure);
        assertSame(failure, exception.getSASLFailure());
        assertEquals(Collections.singletonMap("en", "Call for assistance"), exception.getTexts());
        assertEquals(expectedMessage, exception.getMessage());
    }

    @Test
    public void saslFailureWithoutConditionCanBeSerialized() {
        assertEquals("<failure xmlns='urn:ietf:params:xml:ns:xmpp-sasl'></failure>",
                        new SaslNonza.SASLFailure(null).toXML().toString());
    }
}
