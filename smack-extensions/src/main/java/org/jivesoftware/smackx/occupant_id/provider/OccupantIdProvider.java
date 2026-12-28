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
package org.jivesoftware.smackx.occupant_id.provider;

import java.io.IOException;

import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.provider.ExtensionElementProvider;
import org.jivesoftware.smack.util.ParserUtils;
import org.jivesoftware.smack.xml.XmlPullParser;

import org.jivesoftware.smackx.occupant_id.element.OccupantIdElement;

import org.jxmpp.JxmppContext;

/**
 * The provider for {@link OccupantIdElement}.
 */
public final class OccupantIdProvider extends ExtensionElementProvider<OccupantIdElement> {

    @Override
    public OccupantIdElement parse(XmlPullParser parser, int initialDepth, XmlEnvironment xmlEnvironment,
                    JxmppContext jxmppContext) throws IOException {
        // The specification limits the length of the identifier to 128 characters. This is a requirement for the MUC
        // service, for us the identifier is an opaque string.
        String id = ParserUtils.getRequiredAttribute(parser, OccupantIdElement.ATTR_ID);
        return new OccupantIdElement(id);
    }

}
