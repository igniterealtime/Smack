/*
 *
 * Copyright 2020 Florian Schmaus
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
package org.jivesoftware.smack.c2s;

import org.jivesoftware.smack.c2s.internal.ModularXmppClientToServerConnectionInternal;

public abstract class ModularXmppClientToServerConnectionModule<MD extends ModularXmppClientToServerConnectionModuleDescriptor> {

    protected final MD moduleDescriptor;

    protected final ModularXmppClientToServerConnectionInternal connectionInternal;

    protected ModularXmppClientToServerConnectionModule(MD moduleDescriptor,
                    ModularXmppClientToServerConnectionInternal connectionInternal) {
        this.moduleDescriptor = moduleDescriptor;
        this.connectionInternal = connectionInternal;
    }

    public MD getModuleDescriptor() {
        return moduleDescriptor;
    }

    protected XmppClientToServerTransport getTransport() {
        return null;
    }

    /**
     * Check if this module may restart the stream after the resource was bound, given the configuration of the connection
     * and its active transport. See
     * {@link ModularXmppClientToServerConnectionInternal#mayRestartStreamAfterResourceBinding()}. The default implementation
     * returns <code>false</code>.
     *
     * @return <code>true</code> if this module may restart the stream after the resource was bound.
     */
    protected boolean mayRestartStreamAfterResourceBinding() {
        return false;
    }
}
