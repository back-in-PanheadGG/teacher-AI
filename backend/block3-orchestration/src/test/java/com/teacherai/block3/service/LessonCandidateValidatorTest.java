package com.teacherai.block3.service;

import com.teacherai.contract.chat.IntentSnapshotDTO;
import com.teacherai.contract.knowledge.EvidenceChunkDTO;
import com.teacherai.contract.lesson.BlockType;
import com.teacherai.contract.lesson.CodePayloadDTO;
import com.teacherai.contract.lesson.ExerciseOptionDTO;
import com.teacherai.contract.lesson.ExercisePayloadDTO;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.lesson.LessonCandidateDTO;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LessonCandidateValidatorTest {

    private final LessonCandidateValidator validator = new LessonCandidateValidator();

    private static final EvidenceChunkDTO EVIDENCE = new EvidenceChunkDTO(
            "chunk-1", "mat-1", "讲义.pdf", 0, "二叉树先序遍历", "P.12", 0.9
    );

    @Test
    void knowledgeAloneCannotSatisfyLessonStructure() {
        var valid = candidate(List.of("chunk-1"));
        var knowledgeOnly = new LessonCandidateDTO(valid.title(), valid.learningObjectives(),
                valid.targetAudience(), valid.durationMinutes(), List.of(valid.blocks().get(1)));
        assertThat(validator.policyErrors(knowledgeOnly, List.of(EVIDENCE), null))
                .containsExactlyInAnyOrder("课时缺少 INTRO 导入块", "课时缺少 SUMMARY 总结块");
    }

    @Test
    void acceptsKnowledgeCitationsFromCurrentRetrieval() {
        assertThat(validator.citationErrors(candidate(List.of("chunk-1")), List.of(EVIDENCE))).isEmpty();
    }

    @Test
    void rejectsKnowledgeBlockWithoutCitationWhenEvidenceExists() {
        assertThat(validator.citationErrors(candidate(List.of()), List.of(EVIDENCE)))
                .anyMatch(error -> error.contains("未标注引用来源"));
    }

    @Test
    void rejectsCitationNotReturnedByRetrieval() {
        assertThat(validator.citationErrors(candidate(List.of("chunk-ghost")), List.of(EVIDENCE)))
                .anyMatch(error -> error.contains("chunk-ghost"));
    }

    @Test
    void rejectsFabricatedCitationWhenNoEvidenceWasReturned() {
        assertThat(validator.citationErrors(candidate(List.of("chunk-ghost")), List.of()))
                .anyMatch(error -> error.contains("检索未命中") && error.contains("chunk-ghost"));
    }

    @Test
    void acceptsEmptyCitationsWhenNoEvidenceWasReturned() {
        assertThat(validator.citationErrors(candidate(List.of()), List.of())).isEmpty();
    }

    @Test
    void policyRequiresCodeAndExerciseWhenNeedCodeDemoIsTrue() {
        IntentSnapshotDTO needCode = intent(true);

        assertThat(validator.policyErrors(candidate(List.of("chunk-1")), List.of(EVIDENCE), needCode))
                .anyMatch(error -> error.contains("CODE"))
                .anyMatch(error -> error.contains("EXERCISE"));
        assertThat(validator.policyErrors(withCodeAndExercise(), List.of(EVIDENCE), needCode)).isEmpty();
    }

    @Test
    void policyRejectsCodeWhenNeedCodeDemoIsFalse() {
        assertThat(validator.policyErrors(withCodeAndExercise(), List.of(EVIDENCE), intent(false)))
                .anyMatch(error -> error.contains("不得包含 CODE"));
    }

    @Test
    void policyRejectsNullBlockType() {
        List<LessonBlockDTO> blocks = List.of(
                new LessonBlockDTO("blk_intro_01", BlockType.INTRO, "导入", "导入正文", null, List.of()),
                new LessonBlockDTO("blk_bad_01", null, "无类型块", "正文", null, List.of()),
                new LessonBlockDTO("blk_kp_01", BlockType.KNOWLEDGE, "核心知识", "知识正文", null, List.of("chunk-1"))
        );
        LessonCandidateDTO candidate = new LessonCandidateDTO(
                "二叉树", List.of("目标一", "目标二"), "大二", 45, blocks
        );

        assertThat(validator.policyErrors(candidate, List.of(EVIDENCE), intent(false)))
                .anyMatch(error -> error.contains("blockType 为空"));
    }

    @Test
    void normalizeCitationsTrimsWhitespaceAndRemovesBlankDuplicates() {
        LessonCandidateDTO messy = candidate(List.of("  chunk-1  ", "chunk-1", " "));

        LessonCandidateDTO normalized = validator.normalizeCitations(messy);

        List<String> citations = normalized.blocks().stream()
                .filter(block -> block.blockType() == BlockType.KNOWLEDGE)
                .findFirst()
                .orElseThrow()
                .citedChunkIds();
        assertThat(citations).containsExactly("chunk-1");
        assertThat(validator.citationErrors(normalized, List.of(EVIDENCE))).isEmpty();
    }

    private IntentSnapshotDTO intent(boolean needCodeDemo) {
        return new IntentSnapshotDTO(
                "二叉树", "大二计算机专业", 45, List.of("先序遍历"), List.of("mat-1"),
                needCodeDemo, List.of(), null, null, null
        );
    }

    private LessonCandidateDTO withCodeAndExercise() {
        List<LessonBlockDTO> blocks = List.of(
                new LessonBlockDTO("blk_intro_01", BlockType.INTRO, "导入", "导入正文", null, List.of()),
                new LessonBlockDTO("blk_kp_01", BlockType.KNOWLEDGE, "核心知识", "知识正文",
                        null, List.of("chunk-1")),
                new LessonBlockDTO("blk_code_01", BlockType.CODE, "代码实验", "代码说明",
                        new CodePayloadDTO("python", "print('preorder')"), List.of()),
                new LessonBlockDTO("blk_ex_01", BlockType.EXERCISE, "随堂练习", "选择正确答案",
                        null, List.of(), null, null,
                        new ExercisePayloadDTO(
                                "先序遍历访问顺序？",
                                List.of(new ExerciseOptionDTO("A", "根左右"), new ExerciseOptionDTO("B", "左右根")),
                                "A", "先访问根。", null
                        ), null),
                new LessonBlockDTO("blk_summary_01", BlockType.SUMMARY, "总结", "总结正文", null, List.of())
        );
        return new LessonCandidateDTO(
                "二叉树", List.of("目标一", "目标二"), "大二计算机专业", 45, blocks
        );
    }

    private LessonCandidateDTO candidate(List<String> citations) {
        List<LessonBlockDTO> blocks = List.of(
                new LessonBlockDTO("blk_intro_01", BlockType.INTRO, "导入", "导入正文", null, List.of()),
                new LessonBlockDTO("blk_kp_01", BlockType.KNOWLEDGE, "核心知识", "知识正文", null, citations),
                new LessonBlockDTO("blk_summary_01", BlockType.SUMMARY, "总结", "总结正文", null, List.of())
        );
        return new LessonCandidateDTO("二叉树", List.of("目标一", "目标二"), "大二", 45, blocks);
    }
}
