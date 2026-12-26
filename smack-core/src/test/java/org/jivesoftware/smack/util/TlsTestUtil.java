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

import java.lang.reflect.Proxy;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.security.PublicKey;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Date;
import java.util.Set;

import javax.net.ssl.SSLSession;

/**
 * Utility methods to create TLS sessions for tests of channel binding.
 */
public final class TlsTestUtil {

    /**
     * What {@link Certificate#getEncoded()} of the created certificates returns.
     */
    public static final byte[] ENCODED_CERTIFICATE = "smack-test-certificate".getBytes(StandardCharsets.UTF_8);

    private TlsTestUtil() {
    }

    /**
     * Create a TLS session which only has a protocol and peer certificates.
     *
     * @param protocol the TLS protocol, for example {@link TLSUtils#PROTO_TLSV1_3}.
     * @param peerCertificates the peer certificates.
     * @return the TLS session.
     */
    public static SSLSession createSslSession(String protocol, Certificate... peerCertificates) {
        return (SSLSession) Proxy.newProxyInstance(TlsTestUtil.class.getClassLoader(),
                        new Class<?>[] { SSLSession.class }, (proxy, method, args) -> {
                            switch (method.getName()) {
                            case "getProtocol":
                                return protocol;
                            case "getPeerCertificates":
                                return peerCertificates;
                            case "toString":
                                return "TLS session of a test, using " + protocol;
                            default:
                                throw new UnsupportedOperationException(method.toString());
                            }
                        });
    }

    public static X509Certificate createCertificate(String sigAlgName) {
        return createCertificate(sigAlgName, "1.2.3", null);
    }

    public static X509Certificate createCertificate(String sigAlgName, String sigAlgOid, byte[] sigAlgParams) {
        return new TestCertificate(sigAlgName, sigAlgOid, sigAlgParams);
    }

    /**
     * A certificate which only has a signature algorithm and an encoded form.
     */
    private static final class TestCertificate extends X509Certificate {
        private static final long serialVersionUID = 1L;

        private final String sigAlgName;
        private final String sigAlgOid;
        private final byte[] sigAlgParams;

        private TestCertificate(String sigAlgName, String sigAlgOid, byte[] sigAlgParams) {
            this.sigAlgName = sigAlgName;
            this.sigAlgOid = sigAlgOid;
            this.sigAlgParams = sigAlgParams;
        }

        @Override
        public byte[] getEncoded() {
            return ENCODED_CERTIFICATE.clone();
        }

        @Override
        public String getSigAlgName() {
            return sigAlgName;
        }

        @Override
        public String getSigAlgOID() {
            return sigAlgOid;
        }

        @Override
        public byte[] getSigAlgParams() {
            return sigAlgParams;
        }

        @Override
        public String toString() {
            return "TestCertificate " + sigAlgName;
        }

        @Override
        public void verify(PublicKey key) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void verify(PublicKey key, String sigProvider) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PublicKey getPublicKey() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void checkValidity() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void checkValidity(Date date) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int getVersion() {
            throw new UnsupportedOperationException();
        }

        @Override
        public BigInteger getSerialNumber() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Principal getIssuerDN() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Principal getSubjectDN() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Date getNotBefore() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Date getNotAfter() {
            throw new UnsupportedOperationException();
        }

        @Override
        public byte[] getTBSCertificate() {
            throw new UnsupportedOperationException();
        }

        @Override
        public byte[] getSignature() {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean[] getIssuerUniqueID() {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean[] getSubjectUniqueID() {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean[] getKeyUsage() {
            throw new UnsupportedOperationException();
        }

        @Override
        public int getBasicConstraints() {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean hasUnsupportedCriticalExtension() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Set<String> getCriticalExtensionOIDs() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Set<String> getNonCriticalExtensionOIDs() {
            throw new UnsupportedOperationException();
        }

        @Override
        public byte[] getExtensionValue(String oid) {
            throw new UnsupportedOperationException();
        }
    }
}
