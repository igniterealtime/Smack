/*
 *
 * Copyright 2026 Florian Schmaus.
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
package org.jivesoftware.smackx.ox.exception;

/**
 * Exception that gets thrown by an {@link org.jivesoftware.smackx.ox.crypto.OpenPgpProvider} if an OpenPGP message can not be
 * opened or created. The cause, if there is one, depends on the provider.
 *
 * @since 4.6
 */
public class OpenPgpException extends Exception {

    private static final long serialVersionUID = 1L;

    /**
     * Create a new {@link OpenPgpException}.
     *
     * @param message the reason.
     */
    public OpenPgpException(String message) {
        super(message);
    }

    /**
     * Create a new {@link OpenPgpException} with a cause.
     *
     * @param message the reason.
     * @param cause the exception that caused this one.
     */
    public OpenPgpException(String message, Throwable cause) {
        super(message, cause);
    }
}
