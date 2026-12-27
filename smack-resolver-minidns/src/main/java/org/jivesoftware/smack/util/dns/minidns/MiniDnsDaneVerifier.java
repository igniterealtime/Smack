/*
 *
 * Copyright 2015-2019 Florian Schmaus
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
package org.jivesoftware.smack.util.dns.minidns;

import java.io.IOException;
import java.net.Socket;
import java.security.KeyManagementException;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import org.jivesoftware.smack.util.dns.SmackDaneVerifier;

import org.minidns.dane.DaneVerifier;
import org.minidns.dane.X509TrustManagerUtil;
import org.minidns.dane.java7.DaneExtendedTrustManager;

public class MiniDnsDaneVerifier implements SmackDaneVerifier {

    private static final DaneVerifier VERIFIER = new DaneVerifier();

    private final DaneVerifier verifier;

    private DaneTrustManager daneTrustManager;

    // Package protected constructor. Use MiniDnsDane.newInstance() to create the verifier.
    MiniDnsDaneVerifier() {
        this(VERIFIER);
    }

    // Package protected for testing.
    MiniDnsDaneVerifier(DaneVerifier verifier) {
        this.verifier = verifier;
    }

    @Override
    public void init(SSLContext context, KeyManager[] km, X509TrustManager tm, SecureRandom random) throws KeyManagementException {
        if (daneTrustManager != null) {
            throw new IllegalStateException("DaneProvider was initialized before. Use newInstance() instead.");
        }
        if (tm == null) {
            tm = X509TrustManagerUtil.getDefault();
        }
        DaneTrustManager daneTrustManager = new DaneTrustManager(verifier, tm);
        context.init(km, new TrustManager[] {daneTrustManager}, random);
        this.daneTrustManager = daneTrustManager;
    }

    @Override
    public void finish(SSLSession sslSession) throws CertificateException {
        daneTrustManager.verifyUnlessAlreadyDone(sslSession);
    }

    /**
     * Lets the TLS handshake fail if the certificate can not be verified. Performs PKIX validation, using the base trust
     * manager, unless DANE verification is the only requirement according to the TLSA RR. If the TLSA RRs do not match, or
     * if it is unknown whether they do, then the certificate is rejected.
     */
    private static final class DaneTrustManager extends DaneExtendedTrustManager {

        private final DaneVerifier verifier;

        private final X509TrustManager base;

        /**
         * The verified certificate chains, together with the host and port they were verified for.
         */
        private final Set<List<Object>> verifiedPeers = ConcurrentHashMap.newKeySet();

        private DaneTrustManager(DaneVerifier verifier, X509TrustManager base) {
            super(verifier, base);
            this.verifier = verifier;
            this.base = base;
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
            super.checkServerTrusted(chain, authType, socket);
            String host = ((SSLSocket) socket).getHandshakeSession().getPeerHost();
            verifiedPeers.add(peer(host, socket.getPort(), chain));
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) throws CertificateException {
            super.checkServerTrusted(chain, authType, engine);
            verifiedPeers.add(peer(engine.getPeerHost(), engine.getPeerPort(), chain));
        }

        private static List<Object> peer(String host, int port, Certificate[] chain) {
            return Arrays.asList(host, port, Arrays.asList(chain));
        }

        /**
         * Verify the certificate of an established TLS session, unless this trust manager did so during the handshake. It
         * was possibly not asked if the {@link SSLContext} is shared: something else may have initialized it afterwards with
         * another trust manager, or the session was resumed, after it was established using another trust manager.
         *
         * @param session the TLS session.
         * @throws CertificateException if the certificate can not be verified.
         */
        private void verifyUnlessAlreadyDone(SSLSession session) throws CertificateException {
            final Certificate[] certificates;
            try {
                certificates = session.getPeerCertificates();
            } catch (SSLPeerUnverifiedException e) {
                throw new CertificateException("The server did not provide a certificate", e);
            }

            final String host = session.getPeerHost();
            final int port = session.getPeerPort();
            if (verifiedPeers.contains(peer(host, port, certificates))) {
                return;
            }

            final X509Certificate[] chain = Arrays.copyOf(certificates, certificates.length, X509Certificate[].class);
            // There are no TLSA RRs for IP addresses, see also DaneExtendedTrustManager.
            if (host == null || !DaneVerifier.isIpAddressLiteral(host)) {
                try {
                    if (verifier.daneVerify(chain, host, port).isFullyVerified()) {
                        return;
                    }
                } catch (IOException e) {
                    throw new CertificateException("The certificate of " + host + ':' + port
                                    + " is not verified, as the TLSA query failed", e);
                }
            }
            // The key exchange algorithm is not known here. JSSE also uses "UNKNOWN" in this case, e.g. for TLS 1.3.
            base.checkServerTrusted(chain, "UNKNOWN");
        }
    }
}
