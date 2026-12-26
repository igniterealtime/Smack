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
package org.jivesoftware.smack.sasl.internal;

/**
 * The outcome of the negotiation of channel binding, for a single SASL authentication. It is determined before the
 * authentication starts, as it must not change while the authentication is performed.
 */
public final class ChannelBinding {

    /**
     * We do not support channel binding, or it is disabled.
     */
    public static final ChannelBinding NOT_SUPPORTED = new ChannelBinding("n", null, null);

    /**
     * We support channel binding, but the server appears to not support it.
     */
    public static final ChannelBinding NOT_SUPPORTED_BY_SERVER = new ChannelBinding("y", null, null);

    private final String gs2CbindFlag;
    private final String type;
    private final byte[] data;

    private ChannelBinding(String gs2CbindFlag, String type, byte[] data) {
        this.gs2CbindFlag = gs2CbindFlag;
        this.type = type;
        this.data = data;
    }

    /**
     * Channel binding is used.
     *
     * @param type the name of the channel binding type.
     * @param data the channel binding data.
     * @return the channel binding.
     */
    public static ChannelBinding of(String type, byte[] data) {
        return new ChannelBinding("p=" + type, type, data.clone());
    }

    /**
     * Check if channel binding is used.
     *
     * @return <code>true</code> if channel binding is used.
     */
    public boolean isUsed() {
        return type != null;
    }

    /**
     * Get the value of the GS2 channel binding flag.
     *
     * @return the value of the GS2 channel binding flag.
     * @see <a href="https://www.rfc-editor.org/rfc/rfc5802#section-6">RFC 5802 § 6</a>
     */
    public String getGs2CbindFlag() {
        return gs2CbindFlag;
    }

    /**
     * Get the name of the channel binding type.
     *
     * @return the name of the channel binding type, or <code>null</code> if channel binding is not used.
     */
    public String getType() {
        return type;
    }

    /**
     * Get the channel binding data.
     *
     * @return the channel binding data, or <code>null</code> if channel binding is not used.
     */
    public byte[] getData() {
        return data == null ? null : data.clone();
    }
}
