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
package org.jivesoftware.smack.sasl.core;

import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.stream.Stream;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.DummyConnection.DummyConnectionConfiguration;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The SCRAM mechanisms with channel binding are blacklisted if there is no
 * {@link org.jivesoftware.smack.util.tls.TlsKeyingMaterialExporter}, as it is the case for the tests of smack-core. See
 * smack-java25 for the opposite.
 */
public class ScramPlusBlacklistTest extends SmackTestSuite {

    static Stream<ScramMechanism> mechanisms() {
        return Stream.of(new SCRAMSHA1Mechanism(), new ScramSha256Mechanism(), new ScramSha512Mechanism());
    }

    @ParameterizedTest
    @MethodSource("mechanisms")
    public void plusVariantIsNotEnabledPerDefault(ScramMechanism mechanism) {
        DummyConnectionConfiguration configuration = DummyConnection.getDummyConfigurationBuilder().build();
        assertFalse(configuration.isEnabledSaslMechanism(mechanism.getName() + "-PLUS"));
    }
}
