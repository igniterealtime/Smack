/*
 *
 * Copyright the original author or authors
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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import junit.framework.TestCase;
import org.junit.Test;

/**
 * Test the OmemoConfiguration class.
 */
public class OmemoConfigurationTest {

    @Test
    public void omemoConfigurationTest() {
        @SuppressWarnings("unused") OmemoConfiguration configuration = new OmemoConfiguration();

        // Body hint
        OmemoConfiguration.setAddOmemoHintBody(false);
        assertEquals(false, OmemoConfiguration.getAddOmemoHintBody());
        OmemoConfiguration.setAddOmemoHintBody(true);
        assertEquals(true, OmemoConfiguration.getAddOmemoHintBody());

        // Delete stale devices
        OmemoConfiguration.setDeleteStaleDevices(false);
        assertEquals(false, OmemoConfiguration.getDeleteStaleDevices());
        OmemoConfiguration.setDeleteStaleDevices(true);
        assertEquals(true, OmemoConfiguration.getDeleteStaleDevices());
        OmemoConfiguration.setDeleteStaleDevicesAfterHours(25);
        assertEquals(25, OmemoConfiguration.getDeleteStaleDevicesAfterHours());
        try {
            OmemoConfiguration.setDeleteStaleDevicesAfterHours(-3);
            TestCase.fail("OmemoConfiguration.setDeleteStaleDevicesAfterHours should not accept values <= 0.");
        } catch (IllegalArgumentException e) {
            // Expected.
        }

        // Renew signedPreKeys
        assertTrue(OmemoConfiguration.getRenewOldSignedPreKeys());
        OmemoConfiguration.setRenewOldSignedPreKeys(false);
        assertEquals(false, OmemoConfiguration.getRenewOldSignedPreKeys());
        OmemoConfiguration.setRenewOldSignedPreKeys(true);
        assertEquals(true, OmemoConfiguration.getRenewOldSignedPreKeys());
        OmemoConfiguration.setRenewOldSignedPreKeysAfterHours(77);
        assertEquals(77, OmemoConfiguration.getRenewOldSignedPreKeysAfterHours());
        try {
            OmemoConfiguration.setRenewOldSignedPreKeysAfterHours(0);
            TestCase.fail("OmemoConfiguration.setRenewOldSignedPreKeysAfterHours should not accept values <= 0");
        } catch (IllegalArgumentException e) {
            // Expected
        }
        assertEquals(24 * 30, OmemoConfiguration.getKeepOldSignedPreKeysForHours());
        OmemoConfiguration.setKeepOldSignedPreKeysForHours(99);
        assertEquals(99, OmemoConfiguration.getKeepOldSignedPreKeysForHours());
        try {
            OmemoConfiguration.setKeepOldSignedPreKeysForHours(0);
            TestCase.fail("OmemoConfiguration.setKeepOldSignedPreKeysForHours should not accept values <= 0");
        } catch (IllegalArgumentException e) {
            // Expected
        }
        OmemoConfiguration.setMaxNumberOfStoredSignedPreKeys(6);
        assertEquals(6, OmemoConfiguration.getMaxNumberOfStoredSignedPreKeys());
        try {
            OmemoConfiguration.setMaxNumberOfStoredSignedPreKeys(0);
            TestCase.fail("OmemoConfiguration.setMaxNumberOfStoredSignedPreKeys should not accept values <= 0");
        } catch (IllegalArgumentException e) {
            // Expected
        }

        // Keep used preKeys
        assertEquals(24, OmemoConfiguration.getKeepUsedPreKeysForHours());
        OmemoConfiguration.setKeepUsedPreKeysForHours(0);
        assertEquals(0, OmemoConfiguration.getKeepUsedPreKeysForHours());
        OmemoConfiguration.setKeepUsedPreKeysForHours(24);
        assertEquals(24, OmemoConfiguration.getKeepUsedPreKeysForHours());
        try {
            OmemoConfiguration.setKeepUsedPreKeysForHours(-1);
            TestCase.fail("OmemoConfiguration.setKeepUsedPreKeysForHours should not accept values < 0");
        } catch (IllegalArgumentException e) {
            // Expected
        }

        // Repair broken sessions
        OmemoConfiguration.setRepairBrokenSessionsWithPrekeyMessages(false);
        assertFalse(OmemoConfiguration.getRepairBrokenSessionsWithPreKeyMessages());
        OmemoConfiguration.setRepairBrokenSessionsWithPrekeyMessages(true);
        assertTrue(OmemoConfiguration.getRepairBrokenSessionsWithPreKeyMessages());

        // Complete fresh sessions
        OmemoConfiguration.setCompleteSessionWithEmptyMessage(false);
        assertFalse(OmemoConfiguration.getCompleteSessionWithEmptyMessage());
        OmemoConfiguration.setCompleteSessionWithEmptyMessage(true);
        assertTrue(OmemoConfiguration.getCompleteSessionWithEmptyMessage());
    }
}
