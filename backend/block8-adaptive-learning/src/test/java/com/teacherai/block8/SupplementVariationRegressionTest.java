package com.teacherai.block8;

import com.teacherai.block8.service.UnderstandingAssessmentEngine;
import com.teacherai.contract.learning.LearningContracts.SupplementPayloadDTO;
import com.teacherai.contract.learning.LearningContracts.SupplementStrategy;
import com.teacherai.contract.learning.LearningContracts.UnderstandingLevel;
import com.teacherai.contract.model.ModelAdapterClient;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SupplementVariationRegressionTest {

    @Test
    void equationCourseTwoConsecutiveModelFailuresProduceDistinctSupplementsAndRespectGuard() {
        ModelAdapterClient failingModel = mock(ModelAdapterClient.class);
        when(failingModel.generateStructured(any(), any())).thenThrow(new RuntimeException("upstream unavailable"));

        UnderstandingAssessmentEngine engine = new UnderstandingAssessmentEngine(failingModel, JsonMapper.builder().build());

        SupplementPayloadDTO round1 = engine.buildSupplement(
                UnderstandingLevel.NOT_UNDERSTOOD, 1, 2,
                "七年级数学：一元一次方程", "等式变形与移项", null,
                "为什么移项要变号？", "因为两边同时加减同一个数。",
                "今天我们学习解一元一次方程。", null);

        SupplementPayloadDTO round2 = engine.buildSupplement(
                UnderstandingLevel.NOT_UNDERSTOOD, 2, 2,
                "七年级数学：一元一次方程", "等式变形与移项", null,
                "还是没听懂为什么移项要变号", "因为两边同时加减同一个数。",
                "今天我们学习解一元一次方程。", round1.explanationMarkdown());

        SupplementPayloadDTO round3 = engine.buildSupplement(
                UnderstandingLevel.NOT_UNDERSTOOD, 3, 2,
                "七年级数学：一元一次方程", "等式变形与移项", null,
                "再讲一遍", "解答", "讲稿", round2.explanationMarkdown());

        assertThat(round1.guardReached()).isFalse();
        assertThat(round2.guardReached()).isFalse();
        assertThat(round1.explanationMarkdown()).isNotEqualTo(round2.explanationMarkdown());
        assertThat(round1.concreteExample()).isNotEqualTo(round2.concreteExample());
        assertThat(round1.prerequisiteNote()).isNotEqualTo(round2.prerequisiteNote());
        assertThat(round1.miniQuiz().question()).isNotEqualTo(round2.miniQuiz().question());
        assertThat(round1.explanationMarkdown()).contains("天平");
        assertThat(round2.explanationMarkdown()).contains("逆运算");

        assertThat(round3.guardReached()).isTrue();
        assertThat(round3.strategy()).isEqualTo(SupplementStrategy.FORCE_CONTINUE_GUARD);
    }
}
