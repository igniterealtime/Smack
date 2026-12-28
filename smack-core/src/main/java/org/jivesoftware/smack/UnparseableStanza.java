/*
 *
 * Copyright 2013-2015 Florian Schmaus.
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

/**
 * Representation of an unparsable stanza.
 *
 * @author Florian Schmaus
 *
 */
public class UnparseableStanza {
    private final CharSequence content;
    private final Exception e;

    UnparseableStanza(CharSequence content, Exception e) {
        this.content = content;
        this.e = e;
    }

    /**
     * Get the exception that caused the parser to fail.
     * @return the exception that caused the parser to fail
     */
    public Exception getParsingException() {
        return e;
    }

    /**
     * Retrieve the available content of the stanza. This is the start tag of the stanza, which contains, for example,
     * the 'from', 'id' and 'type' attributes, followed by the part of the stanza that was not yet consumed when parsing
     * failed. The part in between is missing, hence the content is not necessarily well-formed XML. If the remaining
     * part could not be read, then the start tag is followed by a description of the reason.
     *
     * @return the start tag of the stanza followed by its remaining content.
     */
    public CharSequence getContent() {
        return content;
    }

}
