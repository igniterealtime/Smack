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
package org.jivesoftware.smack.util;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.security.AlgorithmParameters;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PSSParameterSpec;

import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

public class TLSUtilsTest {

    private static final String RSASSA_PSS_OID = "1.2.840.113549.1.1.10";

    @ParameterizedTest
    @CsvSource({
        // RFC 5929 § 4.1: SHA-256 is used instead of MD5 and SHA-1.
        "MD5withRSA, SHA-256",
        "SHA1withRSA, SHA-256",
        "SHA1withECDSA, SHA-256",
        "SHA224withRSA, SHA-224",
        "SHA256withRSA, SHA-256",
        "SHA256WITHRSA, SHA-256",
        "SHA256withECDSA, SHA-256",
        "SHA384withECDSA, SHA-384",
        "SHA512withRSA, SHA-512",
        "SHA512/256withRSA, SHA-512/256",
        "SHA3-256withECDSA, SHA3-256",
        "SHA3-512withRSA, SHA3-512",
    })
    public void tlsServerEndPointUsesHashOfSignatureAlgorithm(String signatureAlgorithm, String hashAlgorithm)
                    throws Exception {
        SSLSession sslSession = sessionWith(TlsTestUtil.createCertificate(signatureAlgorithm));
        assertArrayEquals(hash(hashAlgorithm), TLSUtils.getChannelBindingTlsServerEndPoint(sslSession));
    }

    @ParameterizedTest
    @CsvSource({
        "SHA-1, SHA-256",
        "SHA-256, SHA-256",
        "SHA-384, SHA-384",
        "SHA-512, SHA-512",
    })
    public void tlsServerEndPointUsesHashOfRsassaPssParameters(String pssHashAlgorithm, String hashAlgorithm)
                    throws Exception {
        SSLSession sslSession = sessionWith(pssCertificate(pssHashAlgorithm, pssHashAlgorithm));
        assertArrayEquals(hash(hashAlgorithm), TLSUtils.getChannelBindingTlsServerEndPoint(sslSession));
    }

    @Test
    public void tlsServerEndPointIsUndefinedForMultipleHashFunctions() throws Exception {
        SSLSession sslSession = sessionWith(pssCertificate("SHA-256", "SHA-512"));
        assertThrows(NoSuchAlgorithmException.class, () -> TLSUtils.getChannelBindingTlsServerEndPoint(sslSession));
    }

    @Test
    public void tlsServerEndPointIsUndefinedWithoutRsassaPssParameters() {
        SSLSession sslSession = sessionWith(TlsTestUtil.createCertificate("RSASSA-PSS", RSASSA_PSS_OID, null));
        assertThrows(NoSuchAlgorithmException.class, () -> TLSUtils.getChannelBindingTlsServerEndPoint(sslSession));
    }

    @ParameterizedTest
    @ValueSource(strings = { "Ed25519", "Ed448", "EdDSA", "ML-DSA-65", "2.16.840.1.101.3.4.3.10" })
    public void tlsServerEndPointIsUndefinedWithoutHashFunction(String signatureAlgorithm) {
        SSLSession sslSession = sessionWith(TlsTestUtil.createCertificate(signatureAlgorithm));
        assertThrows(NoSuchAlgorithmException.class, () -> TLSUtils.getChannelBindingTlsServerEndPoint(sslSession));
    }

    @Test
    public void tlsServerEndPointRequiresCertificate() {
        assertThrows(SSLPeerUnverifiedException.class,
                        () -> TLSUtils.getChannelBindingTlsServerEndPoint(sessionWith((Certificate[]) null)));
        assertThrows(SSLPeerUnverifiedException.class,
                        () -> TLSUtils.getChannelBindingTlsServerEndPoint(sessionWith()));
    }

    private static byte[] hash(String algorithm) throws NoSuchAlgorithmException {
        return MessageDigest.getInstance(algorithm).digest(TlsTestUtil.ENCODED_CERTIFICATE);
    }

    private static X509Certificate pssCertificate(String hashAlgorithm, String mgfHashAlgorithm) throws Exception {
        AlgorithmParameters algorithmParameters = AlgorithmParameters.getInstance("RSASSA-PSS");
        algorithmParameters.init(new PSSParameterSpec(hashAlgorithm, "MGF1", new MGF1ParameterSpec(mgfHashAlgorithm), 20, 1));
        return TlsTestUtil.createCertificate("RSASSA-PSS", RSASSA_PSS_OID, algorithmParameters.getEncoded());
    }

    private static SSLSession sessionWith(Certificate... certificates) {
        return TlsTestUtil.createSslSession(TLSUtils.PROTO_TLSV1_3, certificates);
    }
}
