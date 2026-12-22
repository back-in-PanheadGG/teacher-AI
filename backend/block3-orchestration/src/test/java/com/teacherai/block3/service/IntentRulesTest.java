package com.teacherai.block3.service;

import com.teacherai.contract.chat.IntentSnapshotDTO;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IntentRulesTest {

    @Test
    void computesMissingFieldsInDeterministicOrder() {
        IntentSnapshotDTO empty = IntentRules.emptyIntent();

        assertThat(empty.missingFields())
                .containsExactly("topic", "targetAudience", "durationMinutes", "keyPoints");
        IntentSnapshotDTO zeroMinutes = new IntentSnapshotDTO(
                "  二叉树 ", " 大二 ", 0, List.of("  ", ""), null, false, List.of(), null, null, null
        );
        assertThat(IntentRules.withMissingFields(zeroMinutes).missingFields())
                .containsExactly("durationMinutes", "keyPoints");
    }

    @Test
    void incrementalMergeKeepsDraftAndSanitizesModelOutput() {
        IntentSnapshotDTO draft = new IntentSnapshotDTO(
                "二叉树", null, null, List.of(), List.of("mat-old"), false, List.of(),
                "会写递归", null, null
        );
        IntentSnapshotDTO extracted = new IntentSnapshotDTO(
                null, " 大二计算机专业 ", 45,
                Arrays.asList("二叉树遍历", " 二叉树遍历 ", "", "先序遍历"),
                List.of("mat-model-invented"), true, List.of("stale"),
                null, "递归边界不清", null
        );

        IntentSnapshotDTO merged = IntentRules.mergeExtracted(draft, extracted, List.of("mat-teacher-choice"));

        assertThat(merged.topic()).isEqualTo("二叉树");
        assertThat(merged.targetAudience()).isEqualTo("大二计算机专业");
        assertThat(merged.durationMinutes()).isEqualTo(45);
        assertThat(merged.keyPoints()).containsExactly("二叉树遍历", "先序遍历");
        assertThat(merged.boundMaterialIds()).containsExactly("mat-teacher-choice");
        assertThat(merged.needCodeDemo()).isTrue();
        assertThat(merged.priorKnowledge()).isEqualTo("会写递归");
        assertThat(merged.painPoint()).isEqualTo("递归边界不清");
        assertThat(merged.missingFields()).isEmpty();
    }

    @Test
    void emptyModelKeyPointsDoNotErasePreviouslyCollectedKeyPoints() {
        IntentSnapshotDTO draft = new IntentSnapshotDTO(
                "二叉树", null, null, List.of("先序遍历"), List.of(), false, List.of(), null, null, null
        );
        IntentSnapshotDTO extracted = new IntentSnapshotDTO(
                "二叉树", "大二计算机专业", 45, List.of(), List.of(), false, List.of(), null, null, null
        );

        IntentSnapshotDTO merged = IntentRules.mergeExtracted(draft, extracted, List.of());

        assertThat(merged.keyPoints()).containsExactly("先序遍历");
        assertThat(merged.missingFields()).isEmpty();
    }

    @Test
    void explicitEmptyBoundListClearsOldBindingAndModelCannotAddMaterials() {
        IntentSnapshotDTO draft = new IntentSnapshotDTO(
                "二叉树", "大二", 45, List.of("遍历"), List.of("mat-old"), false, List.of(),
                null, null, null
        );
        IntentSnapshotDTO extracted = new IntentSnapshotDTO(
                "二叉树", "大二", 45, List.of("遍历"), List.of("mat-fabricated"), false, List.of(),
                null, null, null
        );

        IntentSnapshotDTO updated = IntentRules.mergeExtracted(draft, extracted, List.of());

        assertThat(updated.boundMaterialIds()).isEmpty();
    }

    @Test
    void overrideCanFillIncompleteDraftWithoutMutatingOriginal() {
        IntentSnapshotDTO draft = new IntentSnapshotDTO(
                "二叉树", null, null, List.of(), List.of(), false, List.of(), null, null, null
        );
        IntentSnapshotDTO override = new IntentSnapshotDTO(
                null, "大二计算机专业", 45, List.of("先序遍历"), List.of("mat-test-1"), false, List.of(),
                null, null, "能写出先序遍历"
        );

        IntentSnapshotDTO frozen = IntentRules.applyOverride(draft, override);

        assertThat(frozen.topic()).isEqualTo("二叉树");
        assertThat(frozen.targetAudience()).isEqualTo("大二计算机专业");
        assertThat(frozen.durationMinutes()).isEqualTo(45);
        assertThat(frozen.keyPoints()).containsExactly("先序遍历");
        assertThat(frozen.missingFields()).isEmpty();
        assertThat(draft.targetAudience()).isNull();
        assertThat(draft.keyPoints()).isEmpty();
    }

    @Test
    void partialOverridePreservesNeedCodeDemoUnlessJsonExplicitlyProvidesIt() {
        IntentSnapshotDTO draft = new IntentSnapshotDTO(
                "二叉树", "大二计算机专业", 45, List.of("先序遍历"), List.of("mat-1"), true, List.of(),
                null, null, null
        );
        IntentSnapshotDTO partialOverride = new IntentSnapshotDTO(
                "二叉树遍历", null, null, null, null, false, null, null, null, null
        );

        IntentSnapshotDTO preserved = IntentRules.applyOverride(draft, partialOverride, false);
        IntentSnapshotDTO explicitlyDisabled = IntentRules.applyOverride(draft, partialOverride, true);

        assertThat(preserved.topic()).isEqualTo("二叉树遍历");
        assertThat(preserved.targetAudience()).isEqualTo("大二计算机专业");
        assertThat(preserved.keyPoints()).containsExactly("先序遍历");
        assertThat(preserved.boundMaterialIds()).containsExactly("mat-1");
        assertThat(preserved.needCodeDemo()).isTrue();
        assertThat(explicitlyDisabled.needCodeDemo()).isFalse();
    }

    @Test
    void explicitBlankAndEmptyOverrideFieldsAreNotSilentlyIgnored() {
        IntentSnapshotDTO draft = new IntentSnapshotDTO(
                "二叉树", "大二计算机专业", 45, List.of("先序遍历"), List.of("mat-1"), false, List.of(),
                null, null, null
        );
        IntentSnapshotDTO blankTopic = new IntentSnapshotDTO(
                "   ", null, null, null, null, false, null, null, null, null
        );
        IntentSnapshotDTO emptyKeyPoints = new IntentSnapshotDTO(
                null, null, null, List.of(), null, false, null, null, null, null
        );

        IntentSnapshotDTO afterBlankTopic = IntentRules.applyOverride(draft, blankTopic, false);
        IntentSnapshotDTO afterEmptyKeyPoints = IntentRules.applyOverride(draft, emptyKeyPoints, false);

        assertThat(afterBlankTopic.topic()).isNull();
        assertThat(afterBlankTopic.missingFields()).containsExactly("topic");
        assertThat(afterEmptyKeyPoints.keyPoints()).isEmpty();
        assertThat(afterEmptyKeyPoints.missingFields()).containsExactly("keyPoints");
    }

    @Test
    void nonPositiveDurationInOverrideIsRejected() {
        IntentSnapshotDTO draft = new IntentSnapshotDTO(
                "二叉树", "大二计算机专业", 45, List.of("先序遍历"), List.of(), false, List.of(),
                null, null, null
        );
        IntentSnapshotDTO invalidDuration = new IntentSnapshotDTO(
                null, null, 0, null, null, false, null, null, null, null
        );

        assertThatThrownBy(() -> IntentRules.applyOverride(draft, invalidDuration, false))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getErrorCode())
                        .isEqualTo(ErrorCode.BAD_REQUEST));
    }

    @Test
    void multiTurnSupportsNeedCodeDemoToggleAndIndependentNeedExerciseAndLegacyJson() {
        IntentSnapshotDTO turn1 = new IntentSnapshotDTO(
                "二分查找", "大二学生", 30, List.of("循环边界"), List.of(),
                true, List.of(), null, null, null, null
        );
        // true -> false 且开启独立自测
        IntentSnapshotDTO turn2Extracted = new IntentSnapshotDTO(
                "二分查找", "大二学生", 30, List.of("循环边界"), List.of(),
                false, List.of(), null, null, null, true
        );
        IntentSnapshotDTO merged1 = IntentRules.mergeExtracted(turn1, turn2Extracted, List.of());
        assertThat(merged1.needCodeDemo()).isFalse();
        assertThat(merged1.needExercise()).isTrue();

        // false -> true 且保留已设置的 needExercise
        IntentSnapshotDTO turn3Extracted = new IntentSnapshotDTO(
                "二分查找", "大二学生", 30, List.of("循环边界"), List.of(),
                true, List.of(), null, null, null, null
        );
        IntentSnapshotDTO merged2 = IntentRules.mergeExtracted(merged1, turn3Extracted, List.of());
        assertThat(merged2.needCodeDemo()).isTrue();
        assertThat(merged2.needExercise()).isTrue();

        // 历史 JSON 缺少 needExercise 字段时兼容反序列化
        var mapper = new tools.jackson.databind.ObjectMapper();
        IntentSnapshotDTO legacy = mapper.readValue("""
                {"topic":"分数比较","targetAudience":"四年级","durationMinutes":10,"keyPoints":["同分母"],"boundMaterialIds":[],"needCodeDemo":false,"missingFields":[]}
                """, IntentSnapshotDTO.class);
        assertThat(legacy.needCodeDemo()).isFalse();
        assertThat(legacy.needExercise()).isNull();
        assertThat(IntentRules.withMissingFields(legacy).missingFields()).isEmpty();
    }
}
