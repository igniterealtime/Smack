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
package org.jivesoftware.smack.tcp;

import java.security.cert.CertificateException;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLSession;

import org.jivesoftware.smack.ConnectionConfiguration;

import org.jxmpp.jid.DomainBareJid;
import org.minidns.dnsname.DnsName;

/**
 * Verification that the certificate of the server authenticates the XMPP service, as required by RFC 6120 § 13.7.2.
 * Neither {@link javax.net.ssl.SSLSocket} nor {@link javax.net.ssl.SSLEngine} do this on their own: they only establish
 * that the certificate is trusted, no matter for which domain it was issued.
 */
final class TlsHostnameVerification {

    private static final Logger LOGGER = Logger.getLogger(TlsHostnameVerification.class.getName());

    private TlsHostnameVerification() {
    }

    /**
     * Verify that the certificate presented by the server is valid for the XMPP service domain, using the
     * {@link HostnameVerifier} of the given configuration. This must be invoked after the TLS handshake finished, and
     * before anything is sent over the secured connection.
     *
     * @param configuration the configuration of the connection.
     * @param sslSession the TLS session that was established with the server.
     * @throws CertificateException if the certificate does not authenticate the XMPP service domain.
     */
    static void verify(ConnectionConfiguration configuration, SSLSession sslSession) throws CertificateException {
        final HostnameVerifier verifier = configuration.getHostnameVerifier();
        if (verifier == null) {
            throw new IllegalStateException("No HostnameVerifier set. Use connectionConfiguration.setHostnameVerifier() to configure.");
        }

        final DomainBareJid xmppServiceDomain = configuration.getXMPPServiceDomain();
        final String verifierHostname;
        // Try to convert the XMPP service domain, which potentially includes Unicode characters, into ASCII
        // Compatible Encoding (ACE) to match RFC3280 dNSname IA5String constraint.
        // See also: https://bugzilla.mozilla.org/show_bug.cgi?id=280839#c1
        final DnsName xmppServiceDomainDnsName = configuration.getXmppServiceDomainAsDnsNameIfPossible();
        if (xmppServiceDomainDnsName != null) {
            verifierHostname = xmppServiceDomainDnsName.ace;
        } else {
            LOGGER.log(Level.WARNING, "XMPP service domain name '" + xmppServiceDomain
                            + "' can not be represented as DNS name. TLS X.509 certificate validiation may fail.");
            verifierHostname = xmppServiceDomain.toString();
        }

        if (!verifier.verify(verifierHostname, sslSession)) {
            throw new CertificateException(
                            "Hostname verification of certificate failed. Certificate does not authenticate "
                                            + xmppServiceDomain);
        }
    }
}
