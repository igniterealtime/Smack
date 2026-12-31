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
package org.jivesoftware.smackx.omemo;

import java.util.HashSet;
import java.util.Set;

import org.jivesoftware.smackx.omemo.trust.OmemoFingerprint;

/**
 * Remembers what our published bundle contains, and when it may be published again. The monitor of the
 * {@link OmemoManager} has to be held to use this class.
 */
final class OmemoBundleState {

    /**
     * The minimum time between two attempts to publish the bundle because of received messages. Otherwise everybody could
     * cause a request with every message.
     */
    static final long PUBLICATION_INTERVAL_MILLIS = 60 * 1000;

    /**
     * Limits the interval after failed attempts to about an hour.
     */
    private static final int MAX_BACKOFF_SHIFT = 6;

    private OmemoFingerprint publishedIdentityKey;
    private Set<Integer> publishedPreKeys;
    private int publishedSignedPreKey;

    private boolean purged;
    private boolean publicationScheduled;
    private long publicationId;
    private boolean publicationAttempted;
    private long lastAttemptMillis;
    private int failedAttempts;

    /**
     * Check if our published bundle consists of the given keys. As the ids are not reused for the same identity key, there
     * is no need to compare the other keys.
     *
     * @param identityKey the fingerprint of our identity key.
     * @param preKeys the ids of our preKeys.
     * @param signedPreKey the id of our current signed preKey.
     * @return <code>true</code> if those are the published keys.
     */
    boolean isPublished(OmemoFingerprint identityKey, Set<Integer> preKeys, int signedPreKey) {
        return identityKey.equals(publishedIdentityKey) && preKeys.equals(publishedPreKeys) && signedPreKey == publishedSignedPreKey;
    }

    void setPublished(OmemoFingerprint identityKey, Set<Integer> preKeys, int signedPreKey) {
        publishedIdentityKey = identityKey;
        publishedPreKeys = new HashSet<>(preKeys);
        publishedSignedPreKey = signedPreKey;
        failedAttempts = 0;
        purged = false;
        cancelPublication();
    }

    /**
     * Has to be called if the published bundle is deleted. It is not published in the background anymore until somebody
     * explicitly published it again.
     */
    void setPurged() {
        purged = true;
        cancelPublication();
    }

    boolean isPurged() {
        return purged;
    }

    /**
     * Has to be called before the bundle is published in the background.
     *
     * @param nowMillis the current time.
     */
    void beginAttempt(long nowMillis) {
        publicationAttempted = true;
        lastAttemptMillis = nowMillis;
        failedAttempts++;
    }

    /**
     * Get the time to wait until the bundle may be published in the background.
     *
     * @param nowMillis the current time.
     * @return the time to wait in milliseconds.
     */
    long getDelayMillis(long nowMillis) {
        if (!publicationAttempted) {
            return 0;
        }
        long interval = PUBLICATION_INTERVAL_MILLIS << Math.min(Math.max(failedAttempts - 1, 0), MAX_BACKOFF_SHIFT);
        long elapsed = nowMillis - lastAttemptMillis;
        if (elapsed < 0) {
            // The clock was changed.
            return interval;
        }
        return Math.max(interval - elapsed, 0);
    }

    /**
     * Check if the bundle is going to be published in the background. This stays <code>true</code> while there is no
     * connection to do so.
     *
     * @return <code>true</code> if the bundle is going to be published.
     */
    boolean isPublicationScheduled() {
        return publicationScheduled;
    }

    /**
     * Schedule the publication. This replaces a previously scheduled one, so there is never more than one.
     *
     * @return the id of the scheduled publication, see {@link #isPublicationScheduled(long)}.
     */
    long schedulePublication() {
        publicationScheduled = true;
        publicationId++;
        return publicationId;
    }

    /**
     * Check if a scheduled publication was neither carried out, cancelled nor replaced in the meantime.
     *
     * @param id the id of the publication.
     * @return <code>true</code> if the publication is still to be carried out.
     */
    boolean isPublicationScheduled(long id) {
        return publicationScheduled && publicationId == id;
    }

    void cancelPublication() {
        publicationScheduled = false;
    }
}
