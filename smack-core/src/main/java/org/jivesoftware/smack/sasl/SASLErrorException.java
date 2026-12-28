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

import java.util.Map;

import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.sasl.packet.AbstractSaslFailure;
import org.jivesoftware.smack.sasl.packet.Sasl2Nonza;
import org.jivesoftware.smack.util.StringUtils;

public class SASLErrorException extends XMPPException {

    private static final long serialVersionUID = 6247573875760717257L;

    private final AbstractSaslFailure saslFailure;
    private final String mechanism;
    private final Map<String, String> texts;

    public SASLErrorException(String mechanism, AbstractSaslFailure saslFailure) {
        this(mechanism, saslFailure, saslFailure.getDescriptiveTexts());
    }

    public SASLErrorException(String mechanism, AbstractSaslFailure saslFailure, Map<String, String> texts) {
        super(createMessage(mechanism, saslFailure));
        this.mechanism = mechanism;
        this.saslFailure = saslFailure;
        this.texts = texts;
    }

    private static String createMessage(String mechanism, AbstractSaslFailure saslFailure) {
        StringBuilder sb = new StringBuilder();
        sb.append(saslFailure instanceof Sasl2Nonza.Failure ? "SASL2 error" : "SASLError");
        sb.append(" using ").append(mechanism).append(": ");

        String condition = saslFailure.getSASLErrorString();
        sb.append(condition != null ? condition : "no error condition reported");

        String descriptiveText = saslFailure.getDescriptiveText();
        if (StringUtils.isNotEmpty(descriptiveText)) {
            sb.append(" - ").append(descriptiveText);
        }
        return sb.toString();
    }

    /**
     * Get the SASL error condition, independent of whether SASL or SASL2 (XEP-0388) was used to authenticate. This is a
     * shortcut for {@link AbstractSaslFailure#getSASLError()} of {@link #getSASLFailure()}.
     *
     * @return the SASL error condition, never <code>null</code>.
     * @since 4.6
     */
    public SASLError getSASLError() {
        return saslFailure.getSASLError();
    }

    /**
     * Get the failure element sent by the server. This is a
     * {@link org.jivesoftware.smack.sasl.packet.SaslNonza.SASLFailure} if SASL was used to authenticate, and a
     * {@link org.jivesoftware.smack.sasl.packet.Sasl2Nonza.Failure} if SASL2 (XEP-0388) was used.
     *
     * @return the failure element, never <code>null</code>.
     */
    public AbstractSaslFailure getSASLFailure() {
        return saslFailure;
    }

    public String getMechanism() {
        return mechanism;
    }

    /**
     * Get the descriptive texts sent by the server, with their language as key. The key is the empty string if the server
     * did not specify the language.
     *
     * @return the descriptive texts, may be empty.
     */
    public Map<String, String> getTexts() {
        return texts;
    }
}
