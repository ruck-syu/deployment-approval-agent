package com.deployagent.deployment;

import static com.deployagent.deployment.DeploymentStatus.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

class DeploymentStateMachineTest {

    /** The expected graph, written out independently of the implementation. */
    private static final Map<DeploymentStatus, Set<DeploymentStatus>> EXPECTED = Map.of(
            RECEIVED, EnumSet.of(GATHERING_CONTEXT, FAILED),
            GATHERING_CONTEXT, EnumSet.of(ASSESSING, FAILED),
            ASSESSING, EnumSet.of(AWAITING_APPROVAL, APPROVED, REJECTED, FAILED),
            AWAITING_APPROVAL, EnumSet.of(APPROVED, REJECTED, ASSESSING),
            APPROVED, EnumSet.of(DEPLOYING, FAILED),
            DEPLOYING, EnumSet.of(DONE, FAILED),
            REJECTED, EnumSet.noneOf(DeploymentStatus.class),
            DONE, EnumSet.noneOf(DeploymentStatus.class),
            FAILED, EnumSet.noneOf(DeploymentStatus.class));

    static Stream<Arguments> everyPair() {
        return Stream.of(DeploymentStatus.values())
                .flatMap(from -> Stream.of(DeploymentStatus.values()).map(to -> Arguments.of(from, to)));
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("everyPair")
    void everyPairMatchesTheExpectedGraph(DeploymentStatus from, DeploymentStatus to) {
        boolean expected = EXPECTED.get(from).contains(to);
        assertThat(DeploymentStateMachine.canTransition(from, to)).isEqualTo(expected);
        if (expected) {
            DeploymentStateMachine.validate(from, to);
        } else {
            assertThatThrownBy(() -> DeploymentStateMachine.validate(from, to))
                    .isInstanceOf(IllegalStateTransitionException.class)
                    .hasMessageContaining(from + " -> " + to);
        }
    }

    @ParameterizedTest
    @EnumSource(value = DeploymentStatus.class, names = {"REJECTED", "DONE", "FAILED"})
    void terminalStatesHaveNoExits(DeploymentStatus terminal) {
        assertThat(terminal.isTerminal()).isTrue();
        assertThat(DeploymentStateMachine.allowedFrom(terminal)).isEmpty();
    }

    @Test
    void awaitingApprovalCanOnlyBeResolvedByAHumanDecisionOrReassessment() {
        assertThat(DeploymentStateMachine.allowedFrom(AWAITING_APPROVAL))
                .containsExactlyInAnyOrder(APPROVED, REJECTED, ASSESSING)
                .doesNotContain(FAILED, DEPLOYING, DONE);
    }

    @Test
    void cannotSkipApprovalOnTheWayToDeploying() {
        assertThat(DeploymentStateMachine.canTransition(ASSESSING, DEPLOYING)).isFalse();
        assertThat(DeploymentStateMachine.canTransition(AWAITING_APPROVAL, DEPLOYING)).isFalse();
        assertThat(DeploymentStateMachine.canTransition(RECEIVED, APPROVED)).isFalse();
    }
}
