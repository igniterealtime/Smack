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
package org.jivesoftware.smack.sasl.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;

import javax.net.ssl.SSLSession;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.SmackException.SmackSaslException;
import org.jivesoftware.smack.sasl.SASLMechanism;
import org.jivesoftware.smack.sasl.internal.ChannelBinding;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.TLSUtils;
import org.jivesoftware.smack.util.TlsTestUtil;

import org.junit.jupiter.api.Test;
import org.jxmpp.jid.JidTestUtil;

/**
 * Tests whole SCRAM exchanges with channel binding. They use the user, the password, the salt and the nonces of the
 * examples in RFC 5802 § 5 and RFC 7677 § 3. The proofs and the signatures of the server were computed by an independent
 * implementation, which was verified using those examples.
 */
public class ScramPlusMechanismTest extends SmackTestSuite {

    private static final String SHA1_NONCE = "fyko+d2lbbFgONRv9qkxdawL";
    private static final String SHA1_SERVER_FIRST = "r=fyko+d2lbbFgONRv9qkxdawL3rfcNHYJY1ZVvWVs7j,s=QSXCR+Q6sek8bf92,i=4096";

    private static final String NONCE = "rOprNGfwEbeRWgbNEkqO";
    private static final String SERVER_FIRST = "r=rOprNGfwEbeRWgbNEkqO%hvYDpWUa2RaTCAfuxFIlj)hNlF$k0,s=W22ZaJ0SNY7soEsUEjb6gQ==,i=4096";

    /**
     * The base64 encoded GS2 header "p=tls-server-end-point,,", followed by the SHA-256 hash of the certificate.
     */
    private static final String END_POINT = "cD10bHMtc2VydmVyLWVuZC1wb2ludCwsGmzTptWeNUbHo6NIw2RBnK+HzqA5OkS0ngT3RhN5BqI=";

    private static final SSLSession SSL_SESSION = TlsTestUtil.createSslSession(TLSUtils.PROTO_TLSV1_3,
                    TlsTestUtil.createCertificate("SHA256withRSA"));

    @Test
    public void scramSha1Plus() throws Exception {
        exchange(new ScramSha1PlusMechanism() {
            @Override
            String getRandomAscii() {
                return SHA1_NONCE;
            }
        }, "p=tls-server-end-point,,n=user,r=" + SHA1_NONCE, SHA1_SERVER_FIRST,
                        "c=" + END_POINT + ",r=fyko+d2lbbFgONRv9qkxdawL3rfcNHYJY1ZVvWVs7j,p=9j0F9gUrzhZdfqcs5ZohyEU868Q=",
                        "v=xAlQu6aOq0bY9+I/VPfpJJgqK1g=");
    }

    @Test
    public void scramSha256Plus() throws Exception {
        exchange(new ScramSha256PlusMechanism() {
            @Override
            String getRandomAscii() {
                return NONCE;
            }
        }, "p=tls-server-end-point,,n=user,r=" + NONCE, SERVER_FIRST,
                        "c=" + END_POINT + ",r=rOprNGfwEbeRWgbNEkqO%hvYDpWUa2RaTCAfuxFIlj)hNlF$k0,p=75WKnrLr2ABWUjy77V+U6I0H2VisWDMLdC5VNjd3OSs=",
                        "v=Ub6C7Dp62Htaln+JHAG7u7PvsyhKT3gfCRB/FkLyBvY=");
    }

    @Test
    public void scramSha512Plus() throws Exception {
        exchange(new ScramSha512PlusMechanism() {
            @Override
            String getRandomAscii() {
                return NONCE;
            }
        }, "p=tls-server-end-point,,n=user,r=" + NONCE, SERVER_FIRST,
                        "c=" + END_POINT + ",r=rOprNGfwEbeRWgbNEkqO%hvYDpWUa2RaTCAfuxFIlj)hNlF$k0,p=mskxX0r6rlvicOeZSxjHgnwRyMFRNu1Xhqled0tMw4ePKZvJm8JK45pGkNQWUKJayZiDUgx1jFV8Ur2gR3pQoA==",
                        "v=vqjLURN8rGQNrXVIdi2Zl77A7pZJXchJ4hCKpfC3/ec8bOPLu9GzeLdXPeoF7ysDA0G4sxwHw95e4qyrTS4SfA==");
    }

    @Test
    public void channelBindingNotSupportedByServer() throws Exception {
        SASLMechanism mechanism = new ScramSha256Mechanism() {
            @Override
            protected SASLMechanism newInstance() {
                return this;
            }

            @Override
            String getRandomAscii() {
                return NONCE;
            }
        }.instanceForAuthentication(new DummyConnection(), null, ChannelBinding.NOT_SUPPORTED_BY_SERVER);
        exchange(mechanism, "y,,n=user,r=" + NONCE, SERVER_FIRST,
                        "c=eSws,r=rOprNGfwEbeRWgbNEkqO%hvYDpWUa2RaTCAfuxFIlj)hNlF$k0,p=FoqiHTtQEDE8lz1CdaEe3tK4mS+iMDTl77SPyDS53DY=",
                        "v=dI4KpiQJwBr1+V+K6U1dA6l6I4I9DUNXWND4pcpRU3U=");
    }

    @Test
    public void requiresTlsSession() throws Exception {
        SASLMechanism mechanism = new ScramSha256PlusMechanism();
        String clientFirst = asString(mechanism.getInitialResponse("user", "unused", JidTestUtil.DOMAIN_BARE_JID_1, "pencil", null, null));
        String serverFirst = "r=" + clientFirst.substring(clientFirst.indexOf(",r=") + 3) + "server,s=QSXCR+Q6sek8bf92,i=1";
        assertThrows(SmackSaslException.class, () -> mechanism.evaluateChallengeBytes(asBytes(serverFirst)));
    }

    private static void exchange(SASLMechanism mechanism, String clientFirst, String serverFirst, String clientFinal,
                    String serverFinal) throws SmackSaslException {
        assertEquals(clientFirst, asString(mechanism.getInitialResponse("user", "unused", JidTestUtil.DOMAIN_BARE_JID_1,
                        "pencil", null, SSL_SESSION)));
        assertEquals(clientFinal, asString(mechanism.evaluateChallengeBytes(asBytes(serverFirst))));
        mechanism.evaluateChallengeBytes(asBytes(serverFinal));
        mechanism.afterFinalSaslChallenge();
    }

    private static byte[] asBytes(String string) {
        return string.getBytes(StandardCharsets.UTF_8);
    }

    private static String asString(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
