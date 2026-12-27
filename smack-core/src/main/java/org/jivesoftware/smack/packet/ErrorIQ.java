/*
 *
 * Copyright © 2014-2023 Florian Schmaus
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
package org.jivesoftware.smack.packet;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.xml.XMLConstants;
import javax.xml.namespace.QName;

import org.jivesoftware.smack.packet.id.StandardStanzaIdSource;
import org.jivesoftware.smack.util.PacketParserUtils;
import org.jivesoftware.smack.util.XmlStringBuilder;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

/**
 * An XMPP error IQ.
 * <p>
 * According to RFC 6120 § 8.3.1 "4. An error stanza MUST contain an &lt;error/&gt; child element.", so this class can
 * only be constructed if a stanza error is provided.
 */
public final class ErrorIQ extends IQ {

    public static final String ELEMENT = StanzaError.ERROR;

    private static final Logger LOGGER = Logger.getLogger(ErrorIQ.class.getName());

    private final IQ request;

    private ErrorIQ(Builder builder, IQ request) {
        super(builder, request != null ? request.getChildElementQName() : null);
        Objects.requireNonNull(builder.getError(), "Must provide an stanza error when building error IQs");
        this.request = request;
    }

    public static ErrorIQ createErrorResponse(final IQ request, final StanzaError error) {
        Builder builder = new Builder(error, request);
        builder.setError(error);
        return builder.build();
    }

    @Override
    protected IQChildElementXmlStringBuilder getIQChildElementBuilder(IQChildElementXmlStringBuilder xml) {
        if (request == null) {
            return null;
        }

        return request.getIQChildElementBuilder(xml);
    }

    public static Builder builder(StanzaError error) {
        // Do not use IqData.EMPTY here, as ofType() would change the type of this shared instance.
        IqData iqData = new IqData(StandardStanzaIdSource.DEFAULT).ofType(IQ.Type.error);
        return new Builder(error, iqData);
    }

    public static Builder builder(StanzaError error, IqData iqData) {
        return new Builder(error, iqData);
    }

    public static final class Builder extends IqBuilder<Builder, ErrorIQ> {

        private IQ request;

        Builder(StanzaError error, IqData iqData) {
            super(iqData);
            if (iqData.getType() != IQ.Type.error) {
                throw new IllegalArgumentException("Error IQs must be of type 'error'");
            }
            Objects.requireNonNull(error, "Must provide an stanza error when building error IQs");
            setError(error);
        }

        Builder(StanzaError error, IQ request) {
            this(error, AbstractIqBuilder.createErrorResponse(request));
            this.request = request;
        }

        @Override
        public Builder getThis() {
            return this;
        }

        @Override
        public ErrorIQ build() {
            ErrorIQ errorIq = new ErrorIQ(this, request);
            if (request == null) {
                return errorIq;
            }

            // The error IQ includes the child element of the request, which the request serializes. But not every child
            // element which can be parsed can also be serialized, for example one which is in no namespace, or one
            // which lacks a required attribute. And not every element escapes all the values it serializes, in which
            // case its XML is not what it is supposed to be: the result may not be well-formed, or the child element
            // may end early and be followed by further elements. As the request typically originates from a remote
            // entity, this would allow this entity to terminate the connection, since the error IQ is typically
            // serialized by the thread which writes to the stream, where an exception terminates the connection, and
            // since a server closes a stream which is not well-formed. Or, even worse, it would allow this entity to
            // make us send stanzas of its choice. Therefore determine now if the error IQ serializes to what it is
            // supposed to be. If not, then build the error IQ without the child element of the request: including it
            // is optional (RFC 6120 § 8.3.1).
            String reason;
            try {
                reason = determineWhyNotSerializedAsExpected(errorIq);
            } catch (XmlPullParserException | IOException | RuntimeException | AssertionError e) {
                // An AssertionError is thrown, if assertions are enabled, as XmlStringBuilder asserts that what is
                // appended to it is not null. Without assertions, such a missing value becomes a part which is null,
                // for which determining the length throws a RuntimeException.
                LOGGER.log(Level.FINE, "Not including the child element of the request in the error IQ,"
                                + " as it can not be serialized: " + request, e);
                return new ErrorIQ(this, null);
            }
            if (reason != null) {
                LOGGER.log(Level.FINE, "Not including the child element of the request in the error IQ, as "
                                + reason + ": " + request);
                return new ErrorIQ(this, null);
            }

            return errorIq;
        }

        /**
         * Serialize the given error IQ, which includes the child element of a request, and determine if the result is
         * what it is supposed to be: a single IQ element which consists of the error element and the child element of
         * the request.
         *
         * @param errorIq the error IQ.
         * @return <code>null</code> if the error IQ serializes as expected, or otherwise the reason why it does not.
         * @throws XmlPullParserException if the serialized error IQ is not well-formed.
         * @throws IOException if an I/O error occurs while parsing the serialized error IQ.
         */
        private static String determineWhyNotSerializedAsExpected(ErrorIQ errorIq)
                        throws XmlPullParserException, IOException {
            final QName childElementQName = errorIq.getChildElementQName();
            if (childElementQName == null) {
                // The request has no child element, hence the error IQ only consists of what we created.
                return null;
            }
            if (childElementQName.getLocalPart().isEmpty()) {
                return "the name of its child element is empty";
            }
            final String childElementNamespace = childElementQName.getNamespaceURI();
            if (XMLConstants.XML_NS_URI.equals(childElementNamespace)
                            || XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(childElementNamespace)) {
                // Not every parser rejects the declaration of a reserved namespace.
                return "its child element is in a reserved namespace";
            }

            final XmlStringBuilder xmlStringBuilder = errorIq.toXML(XmlEnvironment.EMPTY);
            // Determining the length visits every part of the serialized error IQ, and throws if a part is null. Such
            // a part is, depending on what consumes the parts, either written as the text "null" or causes an
            // exception. The former is what serializing to a string does, hence this has to be checked on its own.
            xmlStringBuilder.length();
            final String xml = xmlStringBuilder.toString();

            XmlPullParser parser = PacketParserUtils.getParserFor(xml);
            final int iqDepth = parser.getDepth();
            List<QName> iqChildElements = new ArrayList<>(2);
            outerloop: while (true) {
                XmlPullParser.Event event = parser.next();
                switch (event) {
                case START_ELEMENT:
                    if (parser.getDepth() == iqDepth + 1) {
                        iqChildElements.add(parser.getQName());
                    }
                    break;
                case END_ELEMENT:
                    if (parser.getDepth() == iqDepth) {
                        break outerloop;
                    }
                    break;
                case END_DOCUMENT:
                    return "the IQ element is not closed";
                default:
                    // Catch all for incomplete switch (MissingCasesInEnumSwitch) statement.
                    break;
                }
            }
            // Nothing must follow the IQ element. If something does, then the parser either throws or reports it.
            if (parser.next() != XmlPullParser.Event.END_DOCUMENT) {
                return "the IQ element is followed by further content";
            }

            if (iqChildElements.size() != 2
                            || !iqChildElements.get(0).equals(StanzaError.QNAME)
                            || !iqChildElements.get(1).equals(childElementQName)) {
                return "the IQ element does not consist of the error element and the child element of the request, but of "
                                + iqChildElements;
            }

            return null;
        }

    }
}
