/*
 *
 * Copyright 2003-2007 Jive Software.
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

import java.io.IOException;
import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateEncodingException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.logging.Logger;

import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;
import javax.security.auth.callback.CallbackHandler;

import org.jivesoftware.smack.SmackException.NoResponseException;
import org.jivesoftware.smack.SmackException.NotConnectedException;
import org.jivesoftware.smack.SmackException.SmackSaslException;
import org.jivesoftware.smack.XMPPException.XMPPErrorException;
import org.jivesoftware.smack.internal.TlsKeyingMaterial;
import org.jivesoftware.smack.packet.Mechanisms;
import org.jivesoftware.smack.sasl.SASLErrorException;
import org.jivesoftware.smack.sasl.SASLMechanism;
import org.jivesoftware.smack.sasl.core.ScramMechanism;
import org.jivesoftware.smack.sasl.core.ScramSha1PlusMechanism;
import org.jivesoftware.smack.sasl.core.ScramSha256PlusMechanism;
import org.jivesoftware.smack.sasl.core.ScramSha512PlusMechanism;
import org.jivesoftware.smack.sasl.internal.ChannelBinding;
import org.jivesoftware.smack.sasl.packet.SaslChannelBindingFeature;
import org.jivesoftware.smack.sasl.packet.SaslNonza;
import org.jivesoftware.smack.sasl.packet.SaslNonza.SASLFailure;
import org.jivesoftware.smack.sasl.packet.SaslNonza.Success;
import org.jivesoftware.smack.util.StringUtils;
import org.jivesoftware.smack.util.TLSUtils;

import org.jxmpp.jid.DomainBareJid;
import org.jxmpp.jid.EntityBareJid;

/**
 * <p>This class is responsible authenticating the user using SASL, binding the resource
 * to the connection and establishing a session with the server.</p>
 *
 * <p>Once TLS has been negotiated (i.e. the connection has been secured) it is possible to
 * register with the server or authenticate using SASL. If the
 * server supports SASL then Smack will try to authenticate using SASL.</p>
 *
 * <p>The server may support many SASL mechanisms to use for authenticating. Out of the box
 * Smack provides several SASL mechanisms, but it is possible to register new SASL Mechanisms. Use
 * {@link #registerSASLMechanism(SASLMechanism)} to register a new mechanisms.
 *
 * <h2>Channel Binding</h2>
 * <p>
 * The SCRAM mechanisms with channel binding, which have the suffix '-PLUS', bind the authentication to the TLS connection.
 * This allows to detect a man-in-the-middle, even if its certificate is trusted. They are enabled per default if Smack is
 * able to use the channel binding type 'tls-exporter' (RFC 9266). This requires one of the following in the class path:
 * </p>
 * <ul>
 * <li><code>smack-java25</code>, and Java 25 or higher</li>
 * <li><code>smack-android31</code>, and Android 12 (API level 31) or higher</li>
 * </ul>
 * <p>
 * Otherwise, the mechanisms are blacklisted. If the server is known to support the channel binding type
 * 'tls-server-end-point', then they can be enabled by removing them from the blacklist via
 * {@link #unBlacklistSASLMechanism(String)}.
 * </p>
 * <p>
 * If the mechanisms are enabled, then the authentication is aborted if what the server announced regarding channel binding
 * is not consistent, or if there is no common channel binding type, as this could be caused by an attacker. This is
 * required by XEP-0440: SASL Channel-Binding Type Capability, but it also affects servers which do not implement it. To
 * use such a server, add <b>all</b> mechanisms with the suffix '-PLUS' to the blacklist via
 * {@link #blacklistSASLMechanism(String)}, or only enable the desired mechanisms via
 * {@link ConnectionConfiguration.Builder#addEnabledSaslMechanism(String)}.
 * </p>
 * <p>
 * If channel binding can be used, then all other mechanisms which require a password are ignored, no matter which priority
 * they have. See {@link SASLMechanism#requiresPassword()}.
 * </p>
 * <p>
 * Smack is not able to use 'tls-exporter' if the application uses another TLS implementation than the one of the platform,
 * for example a bundled Conscrypt. If the server does not support 'tls-server-end-point' either, then the authentication
 * is performed without channel binding.
 * </p>
 * <p>
 * Note that an attacker is still able to make the server look like one that only supports mechanisms without channel
 * binding, for example PLAIN, which reveals the password. To prevent this, only enable mechanisms with channel binding.
 * Also note that channel binding is not possible if WebSocket or BOSH is used, as Smack has no access to the TLS session
 * then.
 * </p>
 *
 * @see org.jivesoftware.smack.sasl.SASLMechanism
 *
 * @author Gaston Dombiak
 * @author Jay Kline
 */
public final class SASLAuthentication {

    private static final Logger LOGGER = Logger.getLogger(SASLAuthentication.class.getName());

    private static final List<SASLMechanism> REGISTERED_MECHANISMS = new ArrayList<>();

    private static final Set<String> BLACKLISTED_MECHANISMS = new HashSet<>();

    static {
        // Implementations that support channel binding with TLS 1.3 must implement the channel binding type 'tls-exporter'
        // (RFC 9266 § 3). There are servers which only support this type, for example Prosody 13 if it is not configured
        // otherwise. If the SCRAM -PLUS mechanisms were enabled without support for 'tls-exporter', then the
        // authentication would have to be aborted with those servers (XEP-0440 § 3).
        if (!TlsKeyingMaterial.isExporterAvailable()) {
            blacklistSASLMechanism(ScramSha1PlusMechanism.NAME);
            blacklistSASLMechanism(ScramSha256PlusMechanism.NAME);
            blacklistSASLMechanism(ScramSha512PlusMechanism.NAME);
        }
    }

    /**
     * Registers a new SASL mechanism.
     *
     * @param mechanism a SASLMechanism subclass.
     */
    public static void registerSASLMechanism(SASLMechanism mechanism) {
        synchronized (REGISTERED_MECHANISMS) {
            REGISTERED_MECHANISMS.add(mechanism);
            Collections.sort(REGISTERED_MECHANISMS);
        }
    }

    public static List<SASLMechanism> getRegisteredSASLMechanisms() {
        synchronized (REGISTERED_MECHANISMS) {
            return new ArrayList<>(REGISTERED_MECHANISMS);
        }
    }

    public static SASLMechanism getRegisteredSASLMechanism(String mechanismName) {
        synchronized (REGISTERED_MECHANISMS) {
            for (SASLMechanism mechanism : REGISTERED_MECHANISMS) {
                if (mechanism.getName().equals(mechanismName)) {
                    return mechanism;
                }
            }
        }
        return null;
    }

    /**
     * Returns the registered SASLMechanism sorted by the level of preference.
     *
     * @return the registered SASLMechanism sorted by the level of preference.
     */
    public static Map<String, String> getRegisterdSASLMechanisms() {
        Map<String, String> answer = new LinkedHashMap<>();
        synchronized (REGISTERED_MECHANISMS) {
            for (SASLMechanism mechanism : REGISTERED_MECHANISMS) {
                answer.put(mechanism.getClass().getName(), mechanism.toString());
            }
        }
        return answer;
    }

    public static boolean isSaslMechanismRegistered(String saslMechanism) {
        synchronized (REGISTERED_MECHANISMS) {
            for (SASLMechanism mechanism : REGISTERED_MECHANISMS) {
                if (mechanism.getName().equals(saslMechanism)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Unregister a SASLMechanism by it's full class name. For example
     * "org.jivesoftware.smack.sasl.javax.SASLCramMD5Mechanism".
     *
     * @param clazz the SASLMechanism class's name
     * @return true if the given SASLMechanism was removed, false otherwise
     */
    public static boolean unregisterSASLMechanism(String clazz) {
        synchronized (REGISTERED_MECHANISMS) {
            Iterator<SASLMechanism> it = REGISTERED_MECHANISMS.iterator();
            while (it.hasNext()) {
                SASLMechanism mechanism = it.next();
                if (mechanism.getClass().getName().equals(clazz)) {
                    it.remove();
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean blacklistSASLMechanism(String mechanism) {
        synchronized (BLACKLISTED_MECHANISMS) {
            return BLACKLISTED_MECHANISMS.add(mechanism);
        }
    }

    public static boolean unBlacklistSASLMechanism(String mechanism) {
        synchronized (BLACKLISTED_MECHANISMS) {
            return BLACKLISTED_MECHANISMS.remove(mechanism);
        }
    }

    public static Set<String> getBlacklistedSASLMechanisms() {
        return Collections.unmodifiableSet(BLACKLISTED_MECHANISMS);
    }

    private final AbstractXMPPConnection connection;
    private final ConnectionConfiguration configuration;
    private SASLMechanism currentMechanism = null;

    SASLAuthentication(AbstractXMPPConnection connection, ConnectionConfiguration configuration) {
        this.configuration = configuration;
        this.connection = connection;
    }

    /**
     * Performs SASL authentication of the specified user. If SASL authentication was successful
     * then resource binding and session establishment will be performed. This method will return
     * the full JID provided by the server while binding a resource to the connection.<p>
     *
     * The server may assign a full JID with a username or resource different than the requested
     * by this method.
     *
     * @param username the username that is authenticating with the server.
     * @param password the password to send to the server.
     * @param authzid the authorization identifier (typically null).
     * @param sslSession the optional SSL/TLS session (if one was established)
     * @return the used SASLMechanism.
     * @throws XMPPErrorException if there was an XMPP error returned.
     * @throws SASLErrorException if a SASL protocol error was returned.
     * @throws IOException if an I/O error occurred.
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws SmackSaslException if a SASL specific error occurred.
     * @throws NotConnectedException if the XMPP connection is not connected.
     * @throws NoResponseException if there was no response from the remote entity.
     */
    SASLMechanism authenticate(String username, String password, EntityBareJid authzid, SSLSession sslSession)
                    throws XMPPErrorException, SASLErrorException, IOException,
                    InterruptedException, SmackSaslException, NotConnectedException, NoResponseException {
        final SASLMechanism mechanism = selectMechanism(authzid, password, sslSession);
        // The callback handler is only used if there is no password, see ConnectionConfiguration.getCallbackHandler(). Note
        // that not every mechanism supports callback handlers.
        final CallbackHandler callbackHandler = StringUtils.isNullOrEmpty(password) ? configuration.getCallbackHandler() : null;
        final String host = connection.getHost();
        final DomainBareJid xmppServiceDomain = connection.getXMPPServiceDomain();

        synchronized (this) {
            currentMechanism = mechanism;

            if (callbackHandler != null) {
                currentMechanism.authenticate(host, xmppServiceDomain, callbackHandler, authzid, sslSession);
            }
            else {
                currentMechanism.authenticate(username, host, xmppServiceDomain, password, authzid, sslSession);
            }

            final long deadline = System.currentTimeMillis() + connection.getReplyTimeout();
            while (!mechanism.isFinished()) {
                final long now = System.currentTimeMillis();
                if (now >= deadline) break;
                // Wait until SASL negotiation finishes
                wait(deadline - now);
            }
        }

        mechanism.throwExceptionIfRequired();

        return mechanism;
    }

    /**
     * Wrapper for {@link #challengeReceived(String, boolean)}, with <code>finalChallenge</code> set
     * to <code>false</code>.
     *
     * @param challenge the challenge Nonza.
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws InterruptedException if the calling thread was interrupted.
     */
    void challengeReceived(SaslNonza.Challenge challenge) throws SmackException, InterruptedException {
        challengeReceived(challenge.getData(), false);
    }

    /**
     * The server is challenging the SASL authentication we just sent. Forward the challenge
     * to the current SASLMechanism we are using. The SASLMechanism will eventually send a response to
     * the server. The length of the challenge-response sequence varies according to the
     * SASLMechanism in use.
     *
     * @param challenge a base64 encoded string representing the challenge.
     * @param finalChallenge true if this is the last challenge send by the server within the success stanza
     * @throws SmackSaslException if a SASL specific error occurred.
     * @throws NotConnectedException if the XMPP connection is not connected.
     * @throws InterruptedException if the calling thread was interrupted.
     */
    private void challengeReceived(String challenge, boolean finalChallenge) throws SmackSaslException, NotConnectedException, InterruptedException {
        SASLMechanism mechanism;
        synchronized (this) {
            mechanism = currentMechanism;
        }
        mechanism.challengeReceived(challenge, finalChallenge);
    }

    /**
     * Notification message saying that SASL authentication was successful. The next step
     * would be to bind the resource.
     * @param success result of the authentication.
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws NotConnectedException if the XMPP connection is not connected.
     * @throws SmackSaslException if a SASL specific error occurred.
     */
    void authenticated(Success success) throws InterruptedException, SmackSaslException, NotConnectedException {
        // RFC6120 6.3.10 "At the end of the authentication exchange, the SASL server (the XMPP
        // "receiving entity") can include "additional data with success" if appropriate for the
        // SASL mechanism in use. In XMPP, this is done by including the additional data as the XML
        // character data of the <success/> element." The used SASL mechanism should be able to
        // verify the data send by the server in the success stanza, if any.
        if (success.getData() != null) {
            challengeReceived(success.getData(), true);
        }

        // Wake up the thread that is waiting in the #authenticate method
        synchronized (this) {
            currentMechanism.afterFinalSaslChallenge();

            notify();
        }
    }

    /**
     * Notification message saying that SASL authentication has failed. The server may have
     * closed the connection depending on the number of possible retries.
     *
     * @param saslFailure the SASL failure as reported by the server
     * @see <a href="https://tools.ietf.org/html/rfc6120#section-6.5">RFC6120 6.5</a>
     */
    void authenticationFailed(SASLFailure saslFailure) {
        SASLErrorException saslErrorException;
        synchronized (this) {
            saslErrorException = new SASLErrorException(currentMechanism.getName(), saslFailure);
        }
        authenticationFailed(saslErrorException);
    }

    void authenticationFailed(Exception exception) {
        // Wake up the thread that is waiting in the #authenticate method
        synchronized (this) {
            currentMechanism.setException(exception);
            notify();
        }
    }

    public boolean authenticationSuccessful() {
        synchronized (this) {
            if (currentMechanism == null) {
                return false;
            }
            return currentMechanism.isAuthenticationSuccessful();
        }
    }

    String getNameOfLastUsedSaslMechansism() {
        SASLMechanism lastUsedMech = currentMechanism;
        if (lastUsedMech == null) {
            return null;
        }
        return lastUsedMech.getName();
    }

    private SASLMechanism selectMechanism(EntityBareJid authzid, String password, SSLSession sslSession)
                    throws SmackException.SmackSaslException {
        final List<String> serverMechanisms = getServerMechanisms();
        if (serverMechanisms.isEmpty()) {
            LOGGER.warning("Server did not report any SASL mechanisms");
        }
        return selectMechanism(authzid, password, serverMechanisms, connection, configuration, sslSession, null);
    }

    /**
     * Select the SASL mechanism for an authentication. If mechanisms with channel binding are enabled, then this also
     * verifies what the server announced regarding channel binding, as required by XEP-0440.
     *
     * @param authzid the authorization identity, or <code>null</code>.
     * @param password the password, or <code>null</code>.
     * @param serverMechanisms the mechanisms offered by the server.
     * @param connection the connection.
     * @param configuration the configuration of the connection.
     * @param sslSession the TLS session of the connection, or <code>null</code> if there is none, or if it is not known.
     * @param skipReasonProvider an optional function which returns the reason why a mechanism should be skipped, or
     *        <code>null</code> if it should not be skipped.
     * @return a new instance of the selected mechanism.
     * @throws SmackSaslException if there is no suitable mechanism, or if the authentication must be aborted because of
     *         what the server announced regarding channel binding.
     */
    public static SASLMechanism selectMechanism(EntityBareJid authzid, String password, List<String> serverMechanisms,
                    AbstractXMPPConnection connection, ConnectionConfiguration configuration, SSLSession sslSession,
                    Function<SASLMechanism, String> skipReasonProvider)
                    throws SmackException.SmackSaslException {
        final boolean passwordAvailable = StringUtils.isNotEmpty(password);

        final ChannelBinding channelBinding = negotiateChannelBinding(authzid, passwordAvailable, serverMechanisms,
                        connection, configuration, sslSession);

        Iterator<SASLMechanism> it = REGISTERED_MECHANISMS.iterator();

        List<String> skipReasons = new ArrayList<>();

        // Iterate in SASL Priority order over registered mechanisms
        while (it.hasNext()) {
            SASLMechanism mechanism = it.next();
            String mechanismName = mechanism.getName();

            if (!serverMechanisms.contains(mechanismName)) {
                continue;
            }

            String skipReason = getSkipReason(mechanism, authzid, configuration);
            if (skipReason == null && mechanism.requiresPassword() && !passwordAvailable) {
                skipReason = "a password is required for it, but none was provided to the connection configuration";
            }
            if (skipReason == null) {
                skipReason = getChannelBindingSkipReason(mechanism, channelBinding);
            }
            if (skipReason == null && skipReasonProvider != null) {
                skipReason = skipReasonProvider.apply(mechanism);
            }
            if (skipReason != null) {
                skipReasons.add("Skipping " + mechanismName + " because " + skipReason);
                continue;
            }

            // Create a new instance of the SASLMechanism for every authentication attempt.
            if (!(mechanism instanceof ScramMechanism)) {
                return mechanism.instanceForAuthentication(connection, configuration);
            }
            if (SaslChannelBindingFeature.TLS_EXPORTER.equals(channelBinding.getType())) {
                connection.lastTlsExporterChannelBindingData = channelBinding.getData();
            }
            return ((ScramMechanism) mechanism).instanceForAuthentication(connection, configuration, channelBinding);
        }

        synchronized (BLACKLISTED_MECHANISMS) {
            // @formatter:off
            throw new SmackException.SmackSaslException(
                            "No supported and enabled SASL Mechanism provided by server. " +
                            "Server announced mechanisms: " + serverMechanisms + ". " +
                            "Registered SASL mechanisms with Smack: " + REGISTERED_MECHANISMS + ". " +
                            "Enabled SASL mechanisms for this connection: " + configuration.getEnabledSaslMechanisms() + ". " +
                            "Blacklisted SASL mechanisms: " + BLACKLISTED_MECHANISMS + ". " +
                            "Skip reasons: " + skipReasons
                            );
            // @formatter:on
        }
    }

    private static boolean isChannelBindingMechanism(String mechanismName) {
        return mechanismName.endsWith("-PLUS");
    }

    private static String getChannelBindingSkipReason(SASLMechanism mechanism, ChannelBinding channelBinding) {
        if (isChannelBindingMechanism(mechanism.getName())) {
            if (!channelBinding.isUsed()) {
                return "channel binding is not possible, as there is no access to the TLS session of the connection, or to"
                                + " its keying material";
            }
        } else if (channelBinding.isUsed() && (mechanism.requiresPassword() || mechanism instanceof ScramMechanism)) {
            return "the server also offers mechanisms with channel binding";
        }
        return null;
    }

    /**
     * Negotiate the channel binding, as specified by the business rules of XEP-0440 § 3.
     * <p>
     * Those rules distinguish between SASL and SASL2 if the server only announced channel binding types, or only
     * mechanisms with channel binding: they require to abort the authentication in case of SASL2, while they allow it or
     * recommend it in case of SASL. We always abort, as an attacker who is able to modify the stream features could
     * otherwise remove the one of SASL2 to avoid it.
     * </p>
     * <p>
     * The rules do not apply if channel binding can not be used at all, which does not depend on what the server
     * announced: if there is no access to a TLS session, if the mechanisms with channel binding are disabled, or if there
     * is no password. Nor do they apply if 'tls-exporter' would have to be used, but the TLS implementation does not allow
     * to export keying material.
     * </p>
     *
     * @param authzid the authorization identity, or <code>null</code>.
     * @param passwordAvailable <code>true</code> if there is a password.
     * @param serverMechanisms the mechanisms offered by the server.
     * @param connection the connection.
     * @param configuration the configuration of the connection.
     * @param sslSession the TLS session of the connection, or <code>null</code>.
     * @return the channel binding.
     * @throws SmackSaslException if the authentication must be aborted.
     * @see <a href="https://xmpp.org/extensions/xep-0440.html#business-rules">XEP-0440 § 3</a>
     */
    private static ChannelBinding negotiateChannelBinding(EntityBareJid authzid, boolean passwordAvailable,
                    List<String> serverMechanisms, AbstractXMPPConnection connection,
                    ConnectionConfiguration configuration, SSLSession sslSession) throws SmackSaslException {
        if (sslSession == null || !passwordAvailable) {
            return ChannelBinding.NOT_SUPPORTED;
        }

        final List<String> usableMechanisms = new ArrayList<>();
        for (SASLMechanism mechanism : getRegisteredSASLMechanisms()) {
            if (isChannelBindingMechanism(mechanism.getName())
                            && getSkipReason(mechanism, authzid, configuration) == null) {
                usableMechanisms.add(mechanism.getName());
            }
        }
        if (usableMechanisms.isEmpty()) {
            return ChannelBinding.NOT_SUPPORTED;
        }

        final List<String> offeredMechanisms = new ArrayList<>();
        for (String serverMechanism : serverMechanisms) {
            if (isChannelBindingMechanism(serverMechanism)) {
                offeredMechanisms.add(serverMechanism);
            }
        }
        final SaslChannelBindingFeature feature = connection.getFeature(SaslChannelBindingFeature.class);
        final Set<String> announcedTypes = feature == null ? Collections.emptySet() : feature.getChannelBindingTypes();

        if (offeredMechanisms.isEmpty() && announcedTypes.isEmpty()) {
            return ChannelBinding.NOT_SUPPORTED_BY_SERVER;
        }
        if (announcedTypes.isEmpty()) {
            throw newChannelBindingException("The server offers the mechanisms " + offeredMechanisms
                            + ", but does not announce the channel binding types it supports", null);
        }
        if (offeredMechanisms.isEmpty()) {
            throw newChannelBindingException("The server announces the channel binding types " + announcedTypes
                            + ", but offers no mechanism with channel binding", null);
        }
        if (Collections.disjoint(offeredMechanisms, usableMechanisms)) {
            throw newChannelBindingException("The server offers the mechanisms " + offeredMechanisms
                            + ", but only the following ones are enabled: " + usableMechanisms, null);
        }

        // XEP-0440 § 3: Use a stronger channel binding type than 'tls-server-end-point' if possible.
        if (announcedTypes.contains(SaslChannelBindingFeature.TLS_EXPORTER)) {
            byte[] data = getTlsExporterChannelBindingData(connection, sslSession);
            if (data != null) {
                if (Arrays.equals(data, connection.lastTlsExporterChannelBindingData)) {
                    // RFC 9266 § 4.1: The channel binding must not be used for more than one authentication mechanism
                    // instance on a given TLS connection.
                    throw new SmackSaslException("The channel binding type 'tls-exporter' was already used for an"
                                    + " authentication on this TLS connection and must not be used again."
                                    + " Disconnect and connect the connection before the next attempt to login");
                }
                return ChannelBinding.of(SaslChannelBindingFeature.TLS_EXPORTER, data);
            }
        }

        Exception tlsServerEndPointException = null;
        if (announcedTypes.contains(SaslChannelBindingFeature.TLS_SERVER_END_POINT)) {
            try {
                return ChannelBinding.of(SaslChannelBindingFeature.TLS_SERVER_END_POINT,
                                TLSUtils.getChannelBindingTlsServerEndPoint(sslSession));
            } catch (SSLPeerUnverifiedException | CertificateEncodingException | NoSuchAlgorithmException
                            | RuntimeException e) {
                tlsServerEndPointException = e;
            }
        }

        if (TlsKeyingMaterial.isExporterAvailable() && isTlsExporterSuitable(sslSession)
                        && announcedTypes.contains(SaslChannelBindingFeature.TLS_EXPORTER)) {
            // There is an exporter, but it can not be used with the TLS implementation of this connection. This is the
            // case if the application uses a different one than the one of the platform, like a bundled Conscrypt. Hence
            // we are a client which does not support channel binding, like in case there is no exporter at all. Aborting
            // would make it impossible to login, and an attacker is not able to cause this.
            return ChannelBinding.NOT_SUPPORTED;
        }

        throw newChannelBindingException("None of the channel binding types " + announcedTypes
                        + " announced by the server can be used with this " + sslSession.getProtocol() + " connection",
                        tlsServerEndPointException);
    }

    /**
     * Get the channel binding data for the channel binding type 'tls-exporter'.
     *
     * @param connection the connection.
     * @param sslSession the TLS session of the connection.
     * @return the channel binding data, or <code>null</code> if the channel binding type can not be used.
     * @see <a href="https://www.rfc-editor.org/rfc/rfc9266">RFC 9266</a>
     */
    private static byte[] getTlsExporterChannelBindingData(AbstractXMPPConnection connection, SSLSession sslSession) {
        if (!isTlsExporterSuitable(sslSession)) {
            return null;
        }
        return connection.exportTlsKeyingMaterial("EXPORTER-Channel-Binding", new byte[0], 32);
    }

    private static boolean isTlsExporterSuitable(SSLSession sslSession) {
        // With TLS 1.2, this would require the extended master secret extension (RFC 9266 § 4.2), and there is no Java API
        // to verify that it was negotiated.
        return TLSUtils.PROTO_TLSV1_3.equals(sslSession.getProtocol());
    }

    private static SmackSaslException newChannelBindingException(String reason, Exception cause) {
        return new SmackSaslException("Authentication aborted, as required by XEP-0440: " + reason + "."
                        + " This could be caused by an attacker."
                        + " If this is not the case, then it can be avoided by disabling the mechanisms with channel binding,"
                        + " which have the suffix '-PLUS'", cause);
    }

    /**
     * Get the reason why the given SASL mechanism must not be selected, considering Smack's blacklist and the
     * connection configuration. Note that this does not consider whether the mechanism is offered by the server or
     * whether credentials required by the mechanism are available.
     *
     * @param mechanism the SASL mechanism.
     * @param authzid the authorization identity, or <code>null</code>.
     * @param configuration the connection configuration.
     * @return the reason why the mechanism must not be selected, or <code>null</code> if it may be selected.
     */
    public static String getSkipReason(SASLMechanism mechanism, EntityBareJid authzid,
                    ConnectionConfiguration configuration) {
        String mechanismName = mechanism.getName();

        synchronized (BLACKLISTED_MECHANISMS) {
            if (BLACKLISTED_MECHANISMS.contains(mechanismName)) {
                return "it is blacklisted by Smack";
            }
        }

        if (!configuration.isEnabledSaslMechanism(mechanismName)) {
            return "it is disabled in the connection configuration";
        }

        if (authzid != null && !mechanism.authzidSupported()) {
            return "authzid is required by connection configuration, but not supported by this SASL mechanism";
        }

        return null;
    }

    private List<String> getServerMechanisms() {
        Mechanisms mechanisms = connection.getFeature(Mechanisms.class);
        if (mechanisms == null) {
            return Collections.emptyList();
        }
        return mechanisms.getMechanisms();
    }
}
