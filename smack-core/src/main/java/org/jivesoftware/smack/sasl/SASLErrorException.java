/*
 *
 * Copyright 2014 Florian Schmaus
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

import java.util.HashMap;
import java.util.Map;

import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.sasl.packet.Sasl2Nonza;
import org.jivesoftware.smack.sasl.packet.SaslNonza.SASLFailure;
import org.jivesoftware.smack.util.StringUtils;

public class SASLErrorException extends XMPPException {

    private static final long serialVersionUID = 6247573875760717257L;

    private final SASLFailure saslFailure;
    private final Sasl2Nonza.Failure sasl2Failure;
    private final String mechanism;
    private final Map<String, String> texts;

    public SASLErrorException(String mechanism, SASLFailure saslFailure) {
        this(mechanism, saslFailure, new HashMap<String, String>());
    }

    public SASLErrorException(String mechanism, SASLFailure saslFailure, Map<String, String> texts) {
        super("SASLError using " + mechanism + ": " + saslFailure.getSASLErrorString());
        this.mechanism = mechanism;
        this.saslFailure = saslFailure;
        this.sasl2Failure = null;
        this.texts = texts;
    }

    public SASLErrorException(String mechanism, Sasl2Nonza.Failure sasl2Failure) {
        this(mechanism, sasl2Failure, sasl2Failure.getDescriptiveTexts());
    }

    public SASLErrorException(String mechanism, Sasl2Nonza.Failure sasl2Failure, Map<String, String> texts) {
        super("SASL2 error using " + mechanism + ": " + sasl2Failure.getSASLErrorString()
                        + (StringUtils.isNotEmpty(sasl2Failure.getDescriptiveText()) ? " - " + sasl2Failure.getDescriptiveText() : ""));
        this.mechanism = mechanism;
        this.saslFailure = null;
        this.sasl2Failure = sasl2Failure;
        this.texts = texts;
    }

    /**
     * Get the SASL error condition, independent of whether SASL or SASL2 (XEP-0388) was used to authenticate.
     * <p>
     * If the server reported no condition, or an unknown one, then this returns {@link SASLError#not_authorized}, since
     * RFC 6120 § 6.5 requires that unknown conditions are treated as generic authentication failure.
     * </p>
     *
     * @return the SASL error condition, never <code>null</code>.
     * @since 4.6
     */
    public SASLError getSASLError() {
        SASLError saslError = saslFailure != null ? saslFailure.getSASLError() : sasl2Failure.getSASLError();
        return saslError != null ? saslError : SASLError.not_authorized;
    }

    /**
     * Get the failure element if SASL was used to authenticate. Consider using {@link #getSASLError()}, which also works
     * if SASL2 was used.
     *
     * @return the SASL failure element, or <code>null</code> if SASL2 was used.
     */
    public SASLFailure getSASLFailure() {
        return saslFailure;
    }

    /**
     * Get the failure element if SASL2 was used to authenticate. Consider using {@link #getSASLError()}, which also
     * works if SASL was used.
     *
     * @return the SASL2 failure element, or <code>null</code> if SASL was used.
     */
    public Sasl2Nonza.Failure getSasl2Failure() {
        return sasl2Failure;
    }

    public String getMechanism() {
        return mechanism;
    }

    public Map<String, String> getTexts() {
        return texts;
    }
}
