/*
 *
 * Copyright 2023 Florian Schmaus.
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import org.junit.jupiter.api.Test;

public class InternetAddressTest {

    @Test
    public void testFromIgnoringZoneId() {
        assertInternetAddressEqualsIgnoringZoneId("fe80::641a:cdff:febd:d665", "fe80::641a:cdff:febd:d665%dummy0");
    }

    /**
     * The address may have been provided by a remote entity, e.g. as the host of a SOCKS5 streamhost.
     */
    @Test
    public void testInternationalizedDomainNameLabel() {
        for (String input : new String[] { "\u65e5\u672c", "m\u00fcnchen", "host" }) {
            InternetAddress internetAddress = InternetAddress.from(input);
            assertInstanceOf(InternetAddress.DomainNameLabel.class, internetAddress);
            assertEquals(input, internetAddress.toString());
        }
    }

    private static void assertInternetAddressEqualsIgnoringZoneId(String expected, String input) {
        InternetAddress internetAddress = InternetAddress.fromIgnoringZoneId(input);
        assertEquals(expected, internetAddress.toString());
        assertEquals(input, internetAddress.getRaw());
    }
}
