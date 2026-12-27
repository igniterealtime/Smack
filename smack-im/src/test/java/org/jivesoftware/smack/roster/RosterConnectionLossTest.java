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
package org.jivesoftware.smack.roster;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.jivesoftware.smack.ConnectionListener;
import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.im.InitSmackIm;
import org.jivesoftware.smack.packet.IQ;
import org.jivesoftware.smack.packet.Presence;
import org.jivesoftware.smack.packet.Stanza;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.packet.StanzaError;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.roster.packet.RosterPacket;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.impl.JidCreate;

/**
 * Tests the roster if the connection is lost or disconnected, especially while the roster is loading.
 */
@Timeout(120)
public class RosterConnectionLossTest extends InitSmackIm {

    /**
     * Long enough that it never elapses, unless something waits for a response which it does not get.
     */
    private static final int REPLY_TIMEOUT = 20_000;

    private static final BareJid ROMEO = JidCreate.entityBareFromOrThrowUnchecked("romeo@example.net");

    private LossyConnection connection;
    private Roster roster;
    private BlockingQueue<Exception> loadingFailures;

    @BeforeEach
    public void setUp() throws Exception {
        connection = new LossyConnection();
        connection.setReplyTimeout(REPLY_TIMEOUT);
        roster = Roster.getInstanceFor(connection);
        loadingFailures = new LinkedBlockingQueue<>();
        roster.addRosterLoadedListener(new RosterLoadedListener() {
            @Override
            public void onRosterLoaded(Roster roster) {
            }

            @Override
            public void onRosterLoadingFailed(Exception exception) {
                loadingFailures.add(exception);
            }
        });
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 4 })
    public void loginDoesNotBlock(int presences) throws Exception {
        establishSessionWithPresences(presences);
        connection.loseConnection();
        connection.establish(false);
        connection.awaitRosterRequest();
        // The connection is lost before the server answered the roster request.
        connection.loseConnection();

        assertDoesNotBlock(() -> connection.establish(false));
        connection.answer(connection.awaitRosterRequest());
        assertTrue(roster.waitUntilLoaded());
        await(() -> !roster.getPresence(ROMEO).isAvailable());
    }

    @Test
    public void disconnectResetsRoster() throws Exception {
        establishSessionWithPresences(1);
        connection.disconnect();
        assertFalse(roster.isLoaded());
        await(() -> !roster.getPresence(ROMEO).isAvailable());
    }

    @Test
    public void disconnectWhileLoadingDoesNotBlock() throws Exception {
        establishSessionWithPresences(1);
        roster.reload();
        assertDoesNotBlock(() -> connection.disconnect());
        assertFalse(roster.isLoaded());
    }

    /**
     * If the user becomes unavailable, then the presences of all contacts are set to unavailable, even if the roster is
     * loading.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void becomingUnavailableWhileLoadingDoesNotWaitForRoster() throws Exception {
        establishSessionWithPresences(1);
        roster.reload();
        connection.firePacketSendingListeners(
                        StanzaBuilder.buildPresence().ofType(Presence.Type.unavailable).build());
        assertDoesNotBlock(() -> await(() -> !roster.getPresence(ROMEO).isAvailable()));
        assertFalse(roster.isLoaded());
    }

    /**
     * Setting the presences of the previous session to unavailable must not cause a warning for every one of them.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void noWarningsAboutPresencesOfPreviousSession() throws Exception {
        final List<String> warnings = new CopyOnWriteArrayList<>();
        final Handler handler = new Handler() {
            @Override
            public void publish(LogRecord logRecord) {
                // Ignore other messages, as they may be about a connection of another test.
                if (Level.WARNING.equals(logRecord.getLevel()) && logRecord.getMessage().startsWith("Roster not loaded")) {
                    warnings.add(logRecord.getMessage());
                }
            }
            @Override
            public void flush() {
            }
            @Override
            public void close() {
            }
        };
        final Logger logger = Logger.getLogger(Roster.class.getName());
        logger.addHandler(handler);
        try {
            establishSessionWithPresences(2);
            connection.loseConnection();
            connection.establish(false);
            connection.answer(connection.awaitRosterRequest());
            assertTrue(roster.waitUntilLoaded());
            roster.reload();
            connection.disconnect();
        } finally {
            logger.removeHandler(handler);
        }
        assertEquals(Collections.emptyList(), warnings);
    }

    /**
     * The failure of a request which was sent in a previous session, usually because the reply timeout elapsed, must not
     * affect the roster that was loaded in the current session.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void requestOfPreviousSessionDoesNotAffectCurrentSession() throws Exception {
        connection.establish(false);
        RosterPacket previousRequest = connection.awaitRosterRequest();
        connection.loseConnection();

        connection.establish(false);
        connection.answer(connection.awaitRosterRequest());
        assertTrue(roster.waitUntilLoaded());

        connection.answerWithError(previousRequest);
        assertNull(loadingFailures.poll(500, TimeUnit.MILLISECONDS));
        assertTrue(roster.isLoaded());
    }

    /**
     * A failure is reported to the listeners even if there is no longer a session, unless there is a newer request.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void loadingFailureIsReportedAfterDisconnect() throws Exception {
        connection.setReplyTimeout(500);
        connection.establish(false);
        connection.awaitRosterRequest();
        connection.disconnect();
        assertNotNull(loadingFailures.poll(REPLY_TIMEOUT, TimeUnit.MILLISECONDS));
        assertFalse(roster.isLoaded());
    }

    @Test
    public void waitUntilLoadedReturnsIfLoadingFailed() throws Exception {
        connection.establish(false);
        RosterPacket request = connection.awaitRosterRequest();
        FutureTask<Boolean> loaded = startWaitingUntilLoaded();

        connection.answerWithError(request);
        assertDoesNotBlock(() -> assertFalse(loaded.get()));
        assertFalse(roster.isLoaded());
        assertNotNull(loadingFailures.poll(REPLY_TIMEOUT, TimeUnit.MILLISECONDS));
    }

    @Test
    public void waitUntilLoadedReturnsOnDisconnect() throws Exception {
        connection.establish(false);
        connection.awaitRosterRequest();
        FutureTask<Boolean> loaded = startWaitingUntilLoaded();

        connection.disconnect();
        assertDoesNotBlock(() -> assertFalse(loaded.get()));
    }

    /**
     * If the connection was lost, and a new session gets established, then the roster is requested again. A thread which is
     * already waiting for the roster has to wait until this request is answered. Repeated, as it depends on the timing.
     *
     * @throws Exception if an exception occurs.
     */
    @RepeatedTest(20)
    public void waitUntilLoadedContinuesInNextSession() throws Exception {
        connection.establish(false);
        connection.awaitRosterRequest();
        FutureTask<Boolean> loaded = startWaitingUntilLoaded();

        connection.loseConnection();
        connection.establish(false);
        connection.answer(connection.awaitRosterRequest());
        assertTrue(loaded.get());
    }

    /**
     * The presence of a contact which is received while the roster is loading has to wait for the roster, as listeners are
     * only notified about contacts of the roster.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void receivedPresenceWaitsForRoster() throws Exception {
        final BlockingQueue<Presence> changedPresences = new LinkedBlockingQueue<>();
        roster.addRosterListener(new AbstractRosterListener() {
            @Override
            public void presenceChanged(Presence presence) {
                changedPresences.add(presence);
            }
        });
        connection.establish(false);
        RosterPacket request = connection.awaitRosterRequest();
        connection.processStanza(createPresence(0));
        assertNull(changedPresences.poll(500, TimeUnit.MILLISECONDS));
        assertFalse(roster.getPresence(ROMEO).isAvailable());

        connection.answer(request);
        assertNotNull(changedPresences.poll(REPLY_TIMEOUT / 2, TimeUnit.MILLISECONDS));
        assertTrue(roster.getPresence(ROMEO).isAvailable());
    }

    @Test
    public void resumedSessionKeepsRoster() throws Exception {
        establishSessionWithPresences(1);
        // The listeners are invoked by another thread, in the order they were added. Hence the roster was already notified.
        CountDownLatch connectionLost = new CountDownLatch(1);
        connection.addConnectionListener(new ConnectionListener() {
            @Override
            public void connectionClosedOnError(Exception e) {
                connectionLost.countDown();
            }
        });
        connection.loseConnection();
        assertTrue(connectionLost.await(REPLY_TIMEOUT, TimeUnit.MILLISECONDS));
        connection.establish(true);
        assertTrue(roster.isLoaded());
        assertTrue(roster.getPresence(ROMEO).isAvailable());
    }

    private FutureTask<Boolean> startWaitingUntilLoaded() throws InterruptedException {
        FutureTask<Boolean> loaded = new FutureTask<>(() -> roster.waitUntilLoaded());
        Thread thread = new Thread(loaded, "Waiting for roster");
        thread.start();
        await(() -> thread.getState() == Thread.State.TIMED_WAITING);
        return loaded;
    }

    private void establishSessionWithPresences(int count) throws Exception {
        connection.establish(false);
        connection.answer(connection.awaitRosterRequest());
        assertTrue(roster.waitUntilLoaded());
        for (int i = 0; i < count; i++) {
            connection.processStanza(createPresence(i));
        }
        await(() -> roster.getAvailablePresences(ROMEO).size() == count);
    }

    private static Presence createPresence(int resource) {
        return StanzaBuilder.buildPresence()
                        .ofType(Presence.Type.available)
                        .from(JidCreate.fullFromOrThrowUnchecked(ROMEO + "/r" + resource))
                        .build();
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        final long start = System.nanoTime();
        while (!condition.getAsBoolean()) {
            assertTrue(elapsedMillis(start) < 2 * REPLY_TIMEOUT, "The condition was not met in time");
            Thread.sleep(10);
        }
    }

    private static void assertDoesNotBlock(ThrowingRunnable runnable) throws Exception {
        final long start = System.nanoTime();
        runnable.run();
        final long elapsedMillis = elapsedMillis(start);
        // Whatever blocks does so for the whole reply timeout. Do not expect more than necessary, as the machine may be
        // loaded.
        assertTrue(elapsedMillis < REPLY_TIMEOUT / 2, "Took " + elapsedMillis + " ms");
    }

    private static long elapsedMillis(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    /**
     * Unlike {@link DummyConnection}, but like XMPPTCPConnection, this connection does not invoke the
     * <code>connectionClosed()</code> callback if the connection is lost.
     */
    private static final class LossyConnection extends DummyConnection {

        @Override
        public void instantShutdown() {
            authenticated = false;
            connected = false;
        }

        private void loseConnection() {
            notifyConnectionError(new IOException("The connection was lost"));
        }

        private void establish(boolean resumed) throws Exception {
            connect();
            login();
            callConnectionAuthenticatedListener(resumed);
        }

        private RosterPacket awaitRosterRequest() {
            while (true) {
                TopLevelStreamElement element = getSentPacket(20);
                assertNotNull(element, "The roster was not requested");
                if (element instanceof RosterPacket) {
                    return (RosterPacket) element;
                }
            }
        }

        private void answerWithError(RosterPacket request) {
            processStanza(IQ.createErrorResponse(request, StanzaError.Condition.service_unavailable));
        }

        private void answer(RosterPacket request) {
            RosterPacket result = new RosterPacket();
            result.setType(IQ.Type.result);
            result.setTo(getUser());
            result.setStanzaId(request.getStanzaId());
            RosterPacket.Item item = new RosterPacket.Item(ROMEO, "Romeo");
            item.setItemType(RosterPacket.ItemType.both);
            result.addRosterItem(item);
            processStanza((Stanza) result);
        }

        @Override
        protected void firePacketSendingListeners(TopLevelStreamElement element) {
            super.firePacketSendingListeners(element);
        }
    }
}
