package com.teacherai.block3.state;

import com.teacherai.contract.chat.SessionStatus;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SessionStateMachineTest {

    @Test
    void intentCompletionDrivesCollectingAndReadyStates() {
        assertThat(SessionStateMachine.afterIntentUpdated(SessionStatus.COLLECTING, false))
                .isEqualTo(SessionStatus.COLLECTING);
        assertThat(SessionStateMachine.afterIntentUpdated(SessionStatus.COLLECTING, true))
                .isEqualTo(SessionStatus.READY_TO_GENERATE);
        assertThat(SessionStateMachine.afterIntentUpdated(SessionStatus.READY_TO_GENERATE, false))
                .isEqualTo(SessionStatus.COLLECTING);
        assertThat(SessionStateMachine.afterIntentUpdated(SessionStatus.COMPLETED, true))
                .isEqualTo(SessionStatus.READY_TO_GENERATE);
    }

    @Test
    void generationCannotBeStartedTwiceAndReturns40903() {
        assertThatThrownBy(() -> SessionStateMachine.afterGenerationStarted(SessionStatus.GENERATING))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getErrorCode())
                        .isEqualTo(ErrorCode.GENERATION_IN_PROGRESS));

        assertThat(SessionStateMachine.afterGenerationStarted(SessionStatus.READY_TO_GENERATE))
                .isEqualTo(SessionStatus.GENERATING);
    }

    @Test
    void generationAlwaysLeavesGeneratingOnSuccessOrFailure() {
        assertThat(SessionStateMachine.afterGenerationSucceeded(SessionStatus.GENERATING))
                .isEqualTo(SessionStatus.COMPLETED);
        assertThat(SessionStateMachine.afterGenerationFailed(SessionStatus.GENERATING))
                .isEqualTo(SessionStatus.READY_TO_GENERATE);
        assertThat(SessionStateMachine.afterGenerationFailed(SessionStatus.READY_TO_GENERATE))
                .isEqualTo(SessionStatus.READY_TO_GENERATE);
        assertThat(SessionStateMachine.afterGenerationFailed(SessionStatus.GENERATING, false))
                .isEqualTo(SessionStatus.COLLECTING);
    }

    @Test
    void invalidTransitionIsRejected() {
        assertThatThrownBy(() -> SessionStateMachine.afterGenerationSucceeded(SessionStatus.READY_TO_GENERATE))
                .isInstanceOf(IllegalStateException.class);
    }
}
