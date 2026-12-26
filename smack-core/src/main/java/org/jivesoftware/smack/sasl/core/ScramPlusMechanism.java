/*
 *
 * Copyright 2016-2020 Florian Schmaus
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

import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateEncodingException;

import javax.net.ssl.SSLPeerUnverifiedException;

import org.jivesoftware.smack.SmackException.SmackSaslException;
import org.jivesoftware.smack.sasl.internal.ChannelBinding;
import org.jivesoftware.smack.sasl.packet.SaslChannelBindingFeature;
import org.jivesoftware.smack.util.TLSUtils;

/**
 * SCRAM-X-PLUS implementation.
 * <p>
 * The supported channel binding types are
 * </p>
 * <ul>
 * <li>'tls-exporter' (RFC 9266), if TLS 1.3 is used and if there is a
 * {@link org.jivesoftware.smack.util.tls.TlsKeyingMaterialExporter} for the current platform, and</li>
 * <li>'tls-server-end-point' (RFC 5929 § 4).</li>
 * </ul>
 * <p>
 * The channel binding type 'tls-unique' is not supported: there is no Java API for it, it is not defined for TLS 1.3, and
 * it has some flaws (see 3SHAKE, RFC 7627).
 * </p>
 * <p>
 * Note that RFC 7677 § 4 requires that the extended master secret extension (RFC 7627) was negotiated, or that the TLS
 * session was not resumed, if TLS 1.2 is used. Smack can not verify this, as there is no Java API for it.
 * </p>
 *
 * @author Florian Schmaus
 */
public abstract class ScramPlusMechanism extends ScramMechanism {

    protected ScramPlusMechanism(ScramHmac scramHmac) {
        super(scramHmac);
    }

    @Override
    public String getName() {
        return super.getName() + "-PLUS";
    }

    @Override
    protected String getGs2CbindFlag() {
        final ChannelBinding channelBinding = getNegotiatedChannelBinding();
        if (channelBinding == null) {
            return "p=" + SaslChannelBindingFeature.TLS_SERVER_END_POINT;
        }
        return channelBinding.getGs2CbindFlag();
    }

    @Override
    protected byte[] getChannelBindingData() throws SmackSaslException {
        final ChannelBinding channelBinding = getNegotiatedChannelBinding();
        if (channelBinding != null) {
            return channelBinding.getData();
        }

        if (sslSession == null) {
            throw new SmackSaslException(getName() + " requires a TLS session");
        }

        byte[] cbData;
        try {
            cbData = TLSUtils.getChannelBindingTlsServerEndPoint(sslSession);
        }
        catch (SSLPeerUnverifiedException | CertificateEncodingException | NoSuchAlgorithmException e) {
            throw new SmackSaslException(e);
        }
        return cbData;
    }
}
