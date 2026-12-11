/*
 *
 * Copyright 2018-2020 Florian Schmaus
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
package org.jivesoftware.smack.fsm;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.c2s.internal.WalkStateGraphContext;
import org.jivesoftware.smack.fsm.StateDescriptorGraph.GraphVertex;
import org.jivesoftware.smack.util.StringUtils;

public abstract class StateMachineException extends SmackException {

    private static final long serialVersionUID = 1L;

    protected StateMachineException(String message) {
        super(message);
    }

    protected StateMachineException() {
        super();
    }

    public static class SmackMandatoryStateFailedException extends StateMachineException {

        private static final long serialVersionUID = 1L;

        private final StateDescriptor stateDescriptor;

        private final StateTransitionResult failureReason;

        public SmackMandatoryStateFailedException(State state, StateTransitionResult failureReason) {
            super("Could not enter the mandatory state " + state.getStateDescriptor() + ": " + failureReason);
            this.stateDescriptor = state.getStateDescriptor();
            this.failureReason = failureReason;
        }

        /**
         * Get the descriptor of the mandatory state which could not be entered.
         *
         * @return the descriptor of the mandatory state.
         */
        public StateDescriptor getStateDescriptor() {
            return stateDescriptor;
        }

        /**
         * Get the reason why the mandatory state could not be entered.
         *
         * @return the reason why the state could not be entered.
         */
        public StateTransitionResult getFailureReason() {
            return failureReason;
        }
    }

    public static final class SmackStateGraphDeadEndException extends StateMachineException {

        private final List<StateDescriptor> walkedStateGraphPath;

        private final Map<StateDescriptor, StateTransitionResult> failedStates;

        private final StateDescriptor deadEndState;

        private static final long serialVersionUID = 1L;

        private SmackStateGraphDeadEndException(String message, List<StateDescriptor> walkedStateGraphPath,
                        Map<StateDescriptor, StateTransitionResult> failedStates, StateDescriptor deadEndState) {
            super(message);
            this.walkedStateGraphPath = Collections.unmodifiableList(walkedStateGraphPath);
            this.failedStates = Collections.unmodifiableMap(failedStates);
            this.deadEndState = deadEndState;
        }

        /**
         * Get the descriptors of the states which where walked until the dead end was reached. Note that this
         * deliberately does not return the states itself, as those are internal to the connection.
         *
         * @return the descriptors of the walked states.
         */
        public List<StateDescriptor> getWalkedStateGraph() {
            return walkedStateGraphPath;
        }

        /**
         * Get the descriptors of the states which could not be entered, together with the reason.
         *
         * @return the descriptors of the failed states and their failure reason.
         */
        public Map<StateDescriptor, StateTransitionResult> getFailedStates() {
            return failedStates;
        }

        public StateDescriptor getDeadEndState() {
            return deadEndState;
        }

        public static SmackStateGraphDeadEndException from(WalkStateGraphContext walkStateGraphContext, GraphVertex<State> stateVertex) {
            StateDescriptor deadEndState = stateVertex.getElement().getStateDescriptor();
            List<StateDescriptor> walk = walkStateGraphContext.getWalk().stream().map(s -> s.getStateDescriptor()).collect(
                            Collectors.toList());
            // Use a linked map to retain the order in which the states failed.
            Map<StateDescriptor, StateTransitionResult> failedStates = new LinkedHashMap<>();
            for (var entry : walkStateGraphContext.getFailedStates().entrySet()) {
                failedStates.put(entry.getKey().getStateDescriptor(), entry.getValue());
            }

            var sb = new StringBuilder(deadEndState + " can not proceed. Walk: ");
            StringUtils.appendTo(walk, " → ", sb);
            for (var entry : failedStates.entrySet()) {
                sb.append(". ").append(entry.getKey()).append(" failed with: ").append(entry.getValue());
            }

            return new SmackStateGraphDeadEndException(sb.toString(), walk, failedStates, deadEndState);
        }
    }
}
