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
package org.jivesoftware.smackx.ox;

import org.jivesoftware.smack.util.Objects;

import org.jivesoftware.smackx.ox.element.OpenPgpContentElement;

/**
 * The content of an OpenPGP message that was accepted by an {@link OpenPgpContentProcessor}.
 *
 * @param <E> the type of the content element.
 * @since 4.6
 */
public final class OpenedContent<E extends OpenPgpContentElement> {

    private final E element;
    private final OpenPgpMessage openPgpMessage;

    OpenedContent(E element, OpenPgpMessage openPgpMessage) {
        this.element = Objects.requireNonNull(element);
        this.openPgpMessage = Objects.requireNonNull(openPgpMessage);
    }

    /**
     * Get the content element.
     *
     * @return the content element.
     */
    public E getElement() {
        return element;
    }

    /**
     * Get the message with the signatures of the sender. This is the object that was returned by the
     * {@link org.jivesoftware.smackx.ox.crypto.OpenPgpProvider}.
     *
     * @return the message.
     */
    public OpenPgpMessage getOpenPgpMessage() {
        return openPgpMessage;
    }
}
