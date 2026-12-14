/*
 *
 * Copyright 2026 Edward Tie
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
package org.jivesoftware.smackx.rtt;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

import org.jivesoftware.smackx.rtt.packet.RttElement;
import org.jivesoftware.smackx.rtt.packet.RttElement.Action;
import org.jivesoftware.smackx.rtt.packet.RttElement.Event;

/**
 * Builds XEP-0301 updates for one outgoing draft. Callers control consent, dispatch and timing.
 * Use plain, preprocessed text as sent in the final message body.
 */
public final class RttComposer {

    private String previousText;
    private int sequence;

    /**
     * Build the next update, or return null if the draft has not changed.
     * Call from the application's RTT transmission interval.
     *
     * @param text the entire current draft.
     * @return the next update, or null if there is no change to send.
     */
    public RttElement update(String text) {
        Objects.requireNonNull(text);
        if (previousText == null) {
            if (text.isEmpty()) {
                return null;
            }
            sequence = ThreadLocalRandom.current().nextInt() & Integer.MAX_VALUE;
            return snapshot(Event.newMessage, text);
        }
        if (previousText.equals(text)) {
            return null;
        }

        int prefixEnd = commonPrefixEnd(previousText, text);
        List<Action> actions = new ArrayList<>(2);
        if (prefixEnd < previousText.length()) {
            actions.add(Action.erase(null, previousText.codePointCount(prefixEnd, previousText.length())));
        }
        if (prefixEnd < text.length()) {
            actions.add(Action.insert(null, text.substring(prefixEnd)));
        }
        previousText = text;
        return new RttElement(advanceSequence(), Event.edit, null, actions);
    }

    /**
     * Build a full refresh during active composition.
     *
     * @return a refresh, or null if no draft has started.
     */
    public RttElement refresh() {
        if (previousText == null) {
            return null;
        }
        advanceSequence();
        return snapshot(Event.reset, previousText);
    }

    /** Reset after sending the ordinary message body or ending the outgoing draft. */
    public void clear() {
        previousText = null;
    }

    private int advanceSequence() {
        sequence = (sequence + 1) & Integer.MAX_VALUE;
        return sequence;
    }

    private RttElement snapshot(Event event, String text) {
        previousText = text;
        List<Action> actions = text.isEmpty()
                ? Collections.emptyList() : Collections.singletonList(Action.insert(null, text));
        return new RttElement(sequence, event, null, actions);
    }

    private static int commonPrefixEnd(String first, String second) {
        int end = 0;
        while (end < first.length() && end < second.length()) {
            int codePoint = first.codePointAt(end);
            if (codePoint != second.codePointAt(end)) {
                break;
            }
            end += Character.charCount(codePoint);
        }
        return end;
    }
}
