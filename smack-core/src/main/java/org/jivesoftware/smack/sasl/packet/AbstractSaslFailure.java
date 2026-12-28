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
package org.jivesoftware.smack.sasl.packet;

import java.util.List;
import java.util.Map;

import org.jivesoftware.smack.packet.AbstractError;
import org.jivesoftware.smack.packet.Nonza;
import org.jivesoftware.smack.packet.XmlElement;
import org.jivesoftware.smack.sasl.SASLError;
import org.jivesoftware.smack.util.Objects;

/**
 * The failure element the server sends if the authentication failed. This is either a {@link SaslNonza.SASLFailure}, if
 * SASL was used to authenticate, or a {@link Sasl2Nonza.Failure}, if SASL2 (XEP-0388) was used.
 *
 * @see <a href="https://www.rfc-editor.org/rfc/rfc6120.html#section-6.5">RFC 6120 § 6.5 SASL Errors</a>
 * @since 4.6
 */
public abstract class AbstractSaslFailure extends AbstractError implements Nonza {

    private final SASLError saslError;
    private final String saslErrorString;

    AbstractSaslFailure(SASLError saslError, Map<String, String> descriptiveTexts, List<XmlElement> extensions) {
        super(descriptiveTexts, extensions);
        this.saslError = Objects.requireNonNull(saslError, "SASLError must not be null");
        this.saslErrorString = saslError.toString();
    }

    AbstractSaslFailure(String saslErrorString, Map<String, String> descriptiveTexts, List<XmlElement> extensions) {
        super(descriptiveTexts, extensions);
        SASLError saslError = saslErrorString != null ? SASLError.fromString(saslErrorString) : null;
        // RFC 6120 § 6.5 states that unknown conditions must be treated as generic authentication failure.
        this.saslError = saslError != null ? saslError : SASLError.not_authorized;
        this.saslErrorString = saslErrorString;
    }

    /**
     * Get the SASL error condition.
     * <p>
     * If the server reported no condition, or an unknown one, then this returns {@link SASLError#not_authorized}, since
     * RFC 6120 § 6.5 requires that unknown conditions are treated as generic authentication failure. Use
     * {@link #getSASLErrorString()} to get the condition as reported by the server.
     * </p>
     *
     * @return the SASL error condition, never <code>null</code>.
     */
    public final SASLError getSASLError() {
        return saslError;
    }

    /**
     * Get the SASL error condition as reported by the server.
     *
     * @return the SASL error condition as String, or <code>null</code> if the server did not report a condition.
     */
    public final String getSASLErrorString() {
        return saslErrorString;
    }
}
