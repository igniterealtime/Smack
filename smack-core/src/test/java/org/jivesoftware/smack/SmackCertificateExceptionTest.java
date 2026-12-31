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
package org.jivesoftware.smack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.security.cert.CertificateException;

import org.jivesoftware.smack.SmackException.SmackCertificateException;

import org.junit.jupiter.api.Test;

public class SmackCertificateExceptionTest {

    @Test
    public void messageContainsReason() {
        CertificateException reason = new CertificateException("No name matching example.org found");
        SmackCertificateException exception = new SmackCertificateException(reason);

        assertEquals("The certificate of the server was not accepted: No name matching example.org found",
                        exception.getMessage());
        assertSame(reason, exception.getCause());
        assertSame(reason, exception.getCertificateException());
    }

    @Test
    public void messageIsMeaningfulWithoutReason() {
        assertEquals("The certificate of the server was not accepted",
                        new SmackCertificateException(new CertificateException()).getMessage());
    }
}
