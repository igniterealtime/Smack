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

import org.jivesoftware.smackx.rtt.packet.RttElement;
import org.jivesoftware.smackx.rtt.packet.RttElement.Action;

/**
 * Receive state for one sender in one conversation. Use a separate instance for each full sender JID.
 * Feed only live messages admitted by the application's delivery and encryption policy.
 * Wait actions can be used by the caller for presentation pacing.
 */
public final class RttDraft {

    private String text = "";
    private int sequence;
    private boolean synchronizedDraft;

    public String getText() {
        return text;
    }

    public boolean isSynchronized() {
        return synchronizedDraft;
    }

    /** Clear this sender's draft after a final body or when the sender leaves. */
    public void clear() {
        text = "";
        synchronizedDraft = false;
    }

    /**
     * Apply an update to this sender's draft.
     *
     * @param update the incoming RTT update.
     * @return whether the caller should refresh the preview.
     */
    public boolean apply(RttElement update) {
        switch (update.getEvent()) {
        case init:
            return false;
        case cancel:
            clear();
            return true;
        case edit:
            if (!synchronizedDraft || update.getSequence() != ((sequence + 1) & Integer.MAX_VALUE)) {
                if (synchronizedDraft && update.getSequence() == sequence) {
                    return false;
                }
                synchronizedDraft = false;
                return false;
            }
            break;
        case newMessage:
        case reset:
            text = "";
            break;
        }
        for (Action action : update.getActions()) {
            switch (action.getKind()) {
            case insert:
                int insertion = position(action);
                text = text.substring(0, insertion) + action.getText() + text.substring(insertion);
                break;
            case erase:
                int end = position(action);
                int count = Math.min(action.getLength(), text.codePointCount(0, end));
                int start = text.offsetByCodePoints(end, -count);
                text = text.substring(0, start) + text.substring(end);
                break;
            case wait:
                break;
            }
        }
        sequence = update.getSequence();
        synchronizedDraft = true;
        return true;
    }

    private int position(Action action) {
        Integer position = action.getPosition();
        if (position == null) {
            return text.length();
        }
        return text.offsetByCodePoints(0, Math.min(position, text.codePointCount(0, text.length())));
    }
}
