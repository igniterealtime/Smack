/*
 *
 * Copyright 2018 Paul Schaub.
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
package org.jivesoftware.smackx.ox.element;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.jivesoftware.smack.packet.ExtensionElement;
import org.jivesoftware.smack.packet.StandardExtensionElement;
import org.jivesoftware.smack.util.Objects;
import org.jivesoftware.smack.util.XmlStringBuilder;

import org.jivesoftware.smackx.ox.OpenPgpV4Fingerprint;

/**
 * Class that represents a public key list which was announced to a users metadata node.
 *
 * @see <a href="https://xmpp.org/extensions/xep-0373.html#announcing-pubkey-list">
 *     XEP-0373: §4.2 The OpenPGP Public Key Metadata Node</a>
 */
public final class PublicKeysListElement implements ExtensionElement {

    public static final String NAMESPACE = OpenPgpElement.NAMESPACE;
    public static final String ELEMENT = "public-keys-list";

    private final Map<OpenPgpV4Fingerprint, PubkeyMetadataElement> metadata;
    private final List<StandardExtensionElement> unknownEntries;

    private PublicKeysListElement(Builder builder) {
        this.metadata = Collections.unmodifiableMap(new TreeMap<>(builder.metadata));
        this.unknownEntries = Collections.unmodifiableList(new ArrayList<>(builder.unknownEntries));
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * Create a builder with all entries of this list, including the ones of {@link #getUnknownEntries()}.
     *
     * @return a new builder.
     * @since 4.6
     */
    public Builder asBuilder() {
        Builder builder = new Builder();
        builder.metadata.putAll(metadata);
        builder.unknownEntries.addAll(unknownEntries);
        return builder;
    }

    /**
     * Get the metadata of the announced keys.
     *
     * @return a map from the fingerprint of a key to its metadata.
     */
    @SuppressWarnings("NonApiType")
    public Map<OpenPgpV4Fingerprint, PubkeyMetadataElement> getMetadata() {
        return new TreeMap<>(metadata);
    }

    /**
     * Get the entries that are not part of {@link #getMetadata()}, because they are malformed, or because they are defined by
     * a specification that Smack does not know. They probably belong to another client of the same account. Hence they are
     * still part of the XML representation, so that they do not get lost if the list is published again.
     *
     * @return an unmodifiable list of the unknown entries.
     * @since 4.6
     */
    public List<StandardExtensionElement> getUnknownEntries() {
        return unknownEntries;
    }

    @Override
    public String getNamespace() {
        return NAMESPACE;
    }

    @Override
    public String getElementName() {
        return ELEMENT;
    }

    @Override
    public XmlStringBuilder toXML(org.jivesoftware.smack.packet.XmlEnvironment enclosingNamespace) {
        XmlStringBuilder xml = new XmlStringBuilder(this).rightAngleBracket();
        xml.append(metadata.values());
        xml.append(unknownEntries);
        xml.closeElement(this);
        return xml;
    }

    public static final class Builder {

        private final Map<OpenPgpV4Fingerprint, PubkeyMetadataElement> metadata = new TreeMap<>();
        private final List<StandardExtensionElement> unknownEntries = new ArrayList<>();

        private Builder() {
            // Empty
        }

        /**
         * Add the metadata of a key. If there is already metadata of a key with the same fingerprint, then the one with
         * the newest date is kept.
         *
         * @param key the metadata of the key.
         * @return a reference to this builder.
         */
        @SuppressWarnings("JavaUtilDate")
        public Builder addMetadata(PubkeyMetadataElement key) {
            Objects.requireNonNull(key);
            PubkeyMetadataElement existing = metadata.get(key.getV4Fingerprint());
            if (existing == null || key.getDate().after(existing.getDate())) {
                metadata.put(key.getV4Fingerprint(), key);
            }
            return this;
        }

        /**
         * Add an entry as it is, see {@link PublicKeysListElement#getUnknownEntries()}.
         *
         * @param entry the entry.
         * @return a reference to this builder.
         * @since 4.6
         */
        public Builder addUnknownEntry(StandardExtensionElement entry) {
            unknownEntries.add(Objects.requireNonNull(entry));
            return this;
        }

        /**
         * Remove all entries of a key. This includes the unknown ones that have its fingerprint, but, for example, an invalid
         * date, because a fingerprint must not occur more than once in the list, see XEP-0373 § 4.2.
         *
         * @param fingerprint the fingerprint of the key.
         * @return <code>true</code> if there was such an entry.
         * @since 4.6
         */
        public boolean removeMetadata(OpenPgpV4Fingerprint fingerprint) {
            boolean isRemoved = metadata.remove(Objects.requireNonNull(fingerprint)) != null;
            for (Iterator<StandardExtensionElement> it = unknownEntries.iterator(); it.hasNext();) {
                if (isEntryOf(it.next(), fingerprint)) {
                    it.remove();
                    isRemoved = true;
                }
            }
            return isRemoved;
        }

        private static boolean isEntryOf(StandardExtensionElement entry, OpenPgpV4Fingerprint fingerprint) {
            if (!PubkeyMetadataElement.ELEMENT.equals(entry.getElementName()) || !NAMESPACE.equals(entry.getNamespace())) {
                return false;
            }
            String entryFingerprint = entry.getAttributeValue(PubkeyMetadataElement.ATTR_V4_FINGERPRINT);
            return entryFingerprint != null && fingerprint.toString().equalsIgnoreCase(entryFingerprint.trim());
        }

        public PublicKeysListElement build() {
            return new PublicKeysListElement(this);
        }
    }

    public static class PubkeyMetadataElement implements ExtensionElement {

        public static final String ELEMENT = "pubkey-metadata";
        public static final String ATTR_V4_FINGERPRINT = "v4-fingerprint";
        public static final String ATTR_DATE = "date";

        private final OpenPgpV4Fingerprint v4_fingerprint;
        private final Date date;

        /**
         * The element as it was received, or <code>null</code>.
         */
        private final StandardExtensionElement received;

        /**
         * Create the metadata of a key.
         *
         * @param v4_fingerprint the fingerprint of the key.
         * @param date the time at which the key was published.
         */
        public PubkeyMetadataElement(OpenPgpV4Fingerprint v4_fingerprint, Date date) {
            this(v4_fingerprint, date, null);
        }

        /**
         * Create the metadata of a key from a received element. The XML representation is the received element, so that it does
         * not change if it is published again, for example because it has further attributes.
         *
         * @param v4_fingerprint the fingerprint of the key.
         * @param date the time at which the key was published.
         * @param received the received element, or <code>null</code> if there is none.
         * @since 4.6
         */
        public PubkeyMetadataElement(OpenPgpV4Fingerprint v4_fingerprint, Date date, StandardExtensionElement received) {
            this.v4_fingerprint = Objects.requireNonNull(v4_fingerprint);
            this.date = Objects.requireNonNull(date);
            this.received = received;
        }

        /**
         * Get the fingerprint of the key.
         *
         * @return the fingerprint.
         */
        public OpenPgpV4Fingerprint getV4Fingerprint() {
            return v4_fingerprint;
        }

        public Date getDate() {
            return date;
        }

        @Override
        public String getElementName() {
            return ELEMENT;
        }

        @Override
        public String getNamespace() {
            return NAMESPACE;
        }

        @Override
        public XmlStringBuilder toXML(org.jivesoftware.smack.packet.XmlEnvironment enclosingNamespace) {
            if (received != null) {
                return received.toXML(enclosingNamespace);
            }
            XmlStringBuilder xml = new XmlStringBuilder(this)
                    .attribute(ATTR_V4_FINGERPRINT, getV4Fingerprint())
                    .attribute(ATTR_DATE, date).closeEmptyElement();
            return xml;
        }

        @SuppressWarnings("JavaUtilDate")
        @Override
        public int hashCode() {
            return getV4Fingerprint().hashCode() + 3 * getDate().hashCode();
        }

        @SuppressWarnings({"UndefinedEquals", "JavaUtilDate"})
        // TODO: Fix the UndefinedEquals due using Date.equals(Date)
        @Override
        public boolean equals(Object o) {
            if (o == null) {
                return false;
            }

            if (!(o instanceof PubkeyMetadataElement)) {
                return false;
            }

            if (o == this) {
                return true;
            }

            PubkeyMetadataElement otherPubkeyMetadataElement = (PubkeyMetadataElement) o;
            return this.getV4Fingerprint().equals(otherPubkeyMetadataElement.getV4Fingerprint()) &&
                this.getDate().equals(otherPubkeyMetadataElement.getDate());
        }
    }
}
