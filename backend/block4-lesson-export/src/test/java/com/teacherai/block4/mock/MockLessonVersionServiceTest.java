package com.teacherai.block4.mock;

import com.teacherai.block4.TestLessons;
import com.teacherai.block4.render.LessonHtmlRenderer;
import com.teacherai.block4.validator.LessonQualityGateValidator;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.lesson.CodeBlockDTO;
import com.teacherai.contract.lesson.CodePayloadDTO;
import com.teacherai.contract.lesson.ExerciseOptionDTO;
import com.teacherai.contract.lesson.ExercisePayloadDTO;
import com.teacherai.contract.lesson.ExportFormat;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.lesson.LessonCandidateDTO;
import com.teacherai.contract.lesson.LessonExportResponse;
import com.teacherai.contract.lesson.LessonPatchRequest;
import com.teacherai.contract.lesson.LessonSnapshotDTO;
import com.teacherai.contract.lesson.LessonVersionSummaryDTO;
import com.teacherai.contract.lesson.PatchMode;
import com.teacherai.contract.lesson.QualityGateItemDTO;
import com.teacherai.contract.lesson.TermGlossDTO;
import com.teacherai.contract.lesson.ValidationResultDTO;
import com.teacherai.contract.lesson.VersionCommitResultDTO;
import com.teacherai.contract.task.TaskEventPublisher;
import com.teacherai.contract.task.TaskStatus;
import com.teacherai.contract.task.TaskType;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class MockLessonVersionServiceTest {

    private final RecordingTaskEventPublisher taskPublisher = new RecordingTaskEventPublisher();
    private final MockLessonVersionService service = new MockLessonVersionService(
            taskPublisher, new LessonQualityGateValidator(), new LessonHtmlRenderer());

    @Test
    void previewAndHtmlExportAreByteIdenticalAndDeterministic() {
        VersionCommitResultDTO commit = service.commitAndRenderHtml(
                "proj-render", TestLessons.validCandidate(), "提交 v2：离线渲染");

        assertEquals(2, commit.versionNo());
        assertEquals("lesson-proj-render", commit.lessonId());
        assertEquals("ver-demo-projrender", commit.parentVersionId());
        assertEquals("/api/versions/" + commit.versionId() + "/preview", commit.previewUrl());
        assertEquals("提交 v2：离线渲染", commit.commitNote());
        assertNotNull(commit.createdAt());

        LessonSnapshotDTO snapshot = service.getVersion(commit.versionId());
        assertEquals("proj-render", snapshot.projectId());
        assertEquals(commit.versionNo(), snapshot.versionNo());
        assertEquals(commit.versionId(), snapshot.versionId());
        assertEquals(6, snapshot.qualityGate().size());
        assertTrue(snapshot.qualityGate().stream().allMatch(item -> "PASS".equals(item.status())));
        assertEquals("提交 v2：离线渲染", snapshot.commitNote());
        assertEquals(commit.previewUrl(), snapshot.previewUrl());

        String preview = service.renderPreviewHtml(commit.versionId());
        assertEquals(preview, service.renderPreviewHtml(commit.versionId()));
        assertEquals(new LessonHtmlRenderer().render(snapshot), preview);

        LessonExportResponse export = service.createExport(commit.versionId(), ExportFormat.HTML);
        assertEquals("SUCCEEDED", export.status());
        assertEquals("task-1", export.taskId());
        assertEquals("/api/exports/" + export.exportId() + "/download", export.downloadUrl());
        assertTrue(export.exportId().startsWith("exp-"));

        MockLessonVersionService.ExportArtifact artifact = service.getExportArtifact(export.exportId());
        assertEquals("lesson-v2.html", artifact.fileName());
        assertEquals("text/html; charset=UTF-8", artifact.contentType());
        assertArrayEquals(preview.getBytes(StandardCharsets.UTF_8), artifact.bytes());
        assertEquals(preview, new String(artifact.bytes(), StandardCharsets.UTF_8));
        assertTrue(preview.contains("<title>单链表反转：用指针把链子接回去</title>"));
        assertTrue(preview.contains("data-gate=\"PASS\""));

        assertEquals(1, taskPublisher.created.size());
        assertEquals("proj-render", taskPublisher.created.get(0).projectId());
        assertEquals(TaskType.EXPORT, taskPublisher.created.get(0).type());
        assertTrue(taskPublisher.created.get(0).message().contains("HTML"));
        assertEquals(1, taskPublisher.updates.size());
        assertEquals("task-1", taskPublisher.updates.get(0).taskId());
        assertEquals(TaskStatus.SUCCEEDED, taskPublisher.updates.get(0).status());
        assertEquals(100, taskPublisher.updates.get(0).progress());
        Map<?, ?> payload = assertInstanceOf(Map.class, taskPublisher.updates.get(0).payload());
        assertEquals(export.exportId(), payload.get("exportId"));
        assertEquals(export.downloadUrl(), payload.get("downloadUrl"));
        assertEquals("HTML", payload.get("format"));
    }

    @Test
    void commitPersistsGateAndOrderedAggregatedGlossary() {
        VersionCommitResultDTO commit = service.commitAndRenderHtml(
                "proj-glossary", TestLessons.validCandidate(), "提交含术语快照");

        LessonSnapshotDTO snapshot = service.getVersion(commit.versionId());
        assertEquals(6, snapshot.qualityGate().size());
        assertEquals(
                List.of("TITLE_AND_OBJECTIVES", "BLOCK_ID_UNIQUE", "CONTENT_NON_EMPTY",
                        "CODE_AND_BREAKPOINT_VALID", "EXERCISE_COMPLETE", "CITATION_COVERAGE"),
                snapshot.qualityGate().stream().map(QualityGateItemDTO::ruleId).toList());

        assertEquals(List.of("时间复杂度", "空间复杂度", "链表", "循环"),
                snapshot.glossary().stream().map(TermGlossDTO::term).toList());
        TermGlossDTO time = snapshot.glossary().get(0);
        assertEquals("算法运行时间随输入规模增长的趋势", time.formalDef());
        assertEquals("像数包裹，包裹越多越慢", time.plainAnalogy());
        TermGlossDTO loop = snapshot.glossary().get(3);
        assertEquals("重复执行一段代码直到条件不成立", loop.formalDef());
        assertEquals("像绕操场跑圈", loop.plainAnalogy());

        String html = service.renderPreviewHtml(commit.versionId());
        assertTrue(html.contains("<dt>时间复杂度</dt>"));
        assertTrue(html.contains("data-definition=\"算法运行时间随输入规模增长的趋势\""));
    }

    @Test
    void titleAndCitationWarningsArePersistedButDoNotBlockCommits() {
        LessonCandidateDTO oneObjective = TestLessons.candidateWithBlocksAndObjectives(
                TestLessons.validBlocks(), List.of("唯一的学习目标"));
        ValidationResultDTO validation = service.validateCandidate(oneObjective);
        assertTrue(validation.valid());
        assertEquals(List.of(), validation.errors());

        VersionCommitResultDTO titleWarnCommit = service.commitAndRenderHtml(
                "proj-warn-title", oneObjective, "仅一条学习目标，WARN 留痕");
        LessonSnapshotDTO titleWarnSnapshot = service.getVersion(titleWarnCommit.versionId());
        assertEquals(6, titleWarnSnapshot.qualityGate().size());
        assertEquals("WARN", titleWarnSnapshot.qualityGate().get(0).status());
        assertEquals("TITLE_AND_OBJECTIVES", titleWarnSnapshot.qualityGate().get(0).ruleId());
        assertTrue(titleWarnSnapshot.qualityGate().get(0).message().contains("学习目标至少 2 条（当前 1 条）"));
        assertTrue(titleWarnSnapshot.qualityGate().stream().skip(1).allMatch(item -> "PASS".equals(item.status())));
        String titleWarnHtml = service.renderPreviewHtml(titleWarnCommit.versionId());
        assertTrue(titleWarnHtml.contains("data-gate=\"WARN\""));
        assertTrue(titleWarnHtml.contains("质量闸门通过 · 1 项提醒"));

        LessonCandidateDTO uncited = TestLessons.candidateWithBlocks(TestLessons.blocksWithoutCitations());
        VersionCommitResultDTO citationWarnCommit = service.commitAndRenderHtml(
                "proj-warn-citation", uncited, "无引用 WARN 留痕");
        LessonSnapshotDTO citationWarnSnapshot = service.getVersion(citationWarnCommit.versionId());
        assertEquals("WARN", citationWarnSnapshot.qualityGate().get(5).status());
        assertEquals("CITATION_COVERAGE", citationWarnSnapshot.qualityGate().get(5).ruleId());
        assertEquals(LessonQualityGateValidator.NO_CITATION_SUGGESTION,
                citationWarnSnapshot.qualityGate().get(5).message());
        assertTrue(service.renderPreviewHtml(citationWarnCommit.versionId()).contains("质量闸门通过 · 1 项提醒"));
    }

    @Test
    void invalidCandidateIsReportedAndCommitRejected() {
        LessonCandidateDTO invalid = new LessonCandidateDTO(
                "   ",
                List.of("目标一", "目标二"),
                "大二计算机专业",
                45,
                TestLessons.validBlocks());

        ValidationResultDTO validation = service.validateCandidate(invalid);
        assertFalse(validation.valid());
        assertEquals(1, validation.errors().size());
        assertTrue(validation.errors().get(0).startsWith("TITLE_AND_OBJECTIVES: 课时标题为空"));
        assertTrue(validation.errors().get(0).contains("修复建议"));

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.commitAndRenderHtml("proj-invalid", invalid, "不应提交成功"));
        assertEquals(ErrorCode.BAD_REQUEST, error.getErrorCode());
        assertEquals("课时质量闸门未通过：TITLE_AND_OBJECTIVES: 课时标题为空；修复建议：补充非空的课时标题（title）",
                error.getMessage());
        Map<?, ?> detail = assertInstanceOf(Map.class, error.getDetail());
        assertEquals(List.of("TITLE_AND_OBJECTIVES"), detail.get("failedRules"));
        assertEquals(6, assertInstanceOf(List.class, detail.get("qualityGate")).size());
    }

    @Test
    void staleBaseVersionIs40901AndNeverExtendsTheChain() {
        VersionCommitResultDTO v2 = service.commitAndRenderHtml(
                "proj-conflict", TestLessons.validCandidate(), "v2");
        VersionCommitResultDTO v3 = service.commitAndRenderHtml(
                "proj-conflict", TestLessons.validCandidate(), "v3");
        assertEquals(2, v2.versionNo());
        assertEquals(3, v3.versionNo());
        assertEquals(v2.versionId(), v3.parentVersionId());
        assertEquals(3, service.listProjectVersions("proj-conflict").size());

        LessonPatchRequest stale = new LessonPatchRequest(
                v2.versionId(), "blk_kp_01", PatchMode.MANUAL, "用过期基准提交的正文");
        BusinessException conflict = assertThrows(BusinessException.class,
                () -> service.applyPatch(v3.versionId(), stale));

        assertEquals(ErrorCode.VERSION_CONFLICT, conflict.getErrorCode());
        assertEquals(40901, conflict.getErrorCode().getCode());
        assertEquals(409, conflict.getErrorCode().getHttpStatus());
        assertTrue(conflict.getMessage().startsWith("基准版本已过期：当前最新版本为 v3"));
        Map<?, ?> detail = assertInstanceOf(Map.class, conflict.getDetail());
        assertEquals(v3.versionId(), detail.get("latestVersionId"));
        assertEquals(3, ((Number) detail.get("latestVersionNo")).intValue());

        List<LessonVersionSummaryDTO> afterConflict = service.listProjectVersions("proj-conflict");
        assertEquals(3, afterConflict.size());
        assertEquals(v3.versionId(), afterConflict.get(0).versionId());
        LessonBlockDTO untouchedBlock = service.getVersion(v3.versionId()).blocks().stream()
                .filter(block -> block.blockId().equals("blk_kp_01")).findFirst().orElseThrow();
        assertEquals(TestLessons.knowledgeBlock().markdownContent(), untouchedBlock.markdownContent());

        LessonPatchRequest valid = new LessonPatchRequest(
                v3.versionId(), "blk_kp_01", PatchMode.MANUAL, "## 更新后的核心知识\n\n新的正文");
        VersionCommitResultDTO v4 = service.applyPatch(v3.versionId(), valid);
        assertEquals(4, v4.versionNo());
        assertEquals(v3.versionId(), v4.parentVersionId());
        assertEquals("局部修改块 [blk_kp_01] (MANUAL)", v4.commitNote());

        LessonBlockDTO patchedBlock = service.getVersion(v4.versionId()).blocks().stream()
                .filter(block -> block.blockId().equals("blk_kp_01")).findFirst().orElseThrow();
        assertEquals("## 更新后的核心知识\n\n新的正文", patchedBlock.markdownContent());
        assertEquals("核心知识", patchedBlock.sectionLabel());
        assertEquals("gotcha", patchedBlock.calloutType());
        assertEquals(List.of("chunk-2"), patchedBlock.citedChunkIds());
        assertEquals(2, patchedBlock.terms().size());

        LessonBlockDTO originalBlock = service.getVersion(v3.versionId()).blocks().stream()
                .filter(block -> block.blockId().equals("blk_kp_01")).findFirst().orElseThrow();
        assertEquals(TestLessons.knowledgeBlock().markdownContent(), originalBlock.markdownContent());
        assertEquals(4, service.listProjectVersions("proj-conflict").size());
        assertEquals(v4.versionId(), service.listProjectVersions("proj-conflict").get(0).versionId());
    }

    @Test
    void aiPatchAppendsInstructionAndRebuildsGateAndHtml() {
        VersionCommitResultDTO v2 = service.commitAndRenderHtml(
                "proj-ai", TestLessons.validCandidate(), "v2");
        VersionCommitResultDTO v3 = service.applyPatch(v2.versionId(), new LessonPatchRequest(
                v2.versionId(), "blk_summary_01", PatchMode.AI_PATCH, "强调先保存 next"));

        assertEquals(3, v3.versionNo());
        assertEquals(v2.versionId(), v3.parentVersionId());
        assertEquals("局部修改块 [blk_summary_01] (AI_PATCH)", v3.commitNote());
        LessonSnapshotDTO snapshot = service.getVersion(v3.versionId());
        LessonBlockDTO summary = snapshot.blocks().stream()
                .filter(block -> block.blockId().equals("blk_summary_01")).findFirst().orElseThrow();
        assertEquals(TestLessons.summaryBlock().markdownContent()
                + "\n\n> [AI 局部补丁优化] 强调先保存 next", summary.markdownContent());
        assertEquals("课堂总结", summary.sectionLabel());
        assertEquals("tip", summary.calloutType());
        assertEquals(TestLessons.summaryBlock().terms(), summary.terms());

        assertEquals(6, snapshot.qualityGate().size());
        assertTrue(snapshot.qualityGate().stream().allMatch(item -> "PASS".equals(item.status())));
        assertEquals(4, snapshot.glossary().size());
        String html = service.renderPreviewHtml(v3.versionId());
        assertTrue(html.contains("data-version-id=\"" + v3.versionId() + "\""));
        assertTrue(html.contains("<p>[AI 局部补丁优化] 强调先保存 next</p>"));
    }

    @Test
    void aiPatchOnCodeBlockWithNullMarkdownDoesNotPrependNull() {
        LessonBlockDTO codeBase = TestLessons.codeBlock();
        LessonBlockDTO nullMdCode = new LessonBlockDTO(
                codeBase.blockId(), codeBase.blockType(), codeBase.title(), null,
                codeBase.codePayload(), codeBase.citedChunkIds(), codeBase.sectionLabel(),
                codeBase.calloutType(), codeBase.exercisePayload(), codeBase.terms());
        LessonCandidateDTO candidate = TestLessons.candidateWithBlocks(
                TestLessons.replaceBlock(TestLessons.validBlocks(), 2, nullMdCode));
        VersionCommitResultDTO v2 = service.commitAndRenderHtml("proj-ai-null-md", candidate, "v2");

        VersionCommitResultDTO v3 = service.applyPatch(v2.versionId(), new LessonPatchRequest(
                v2.versionId(), codeBase.blockId(), PatchMode.AI_PATCH, "补充循环不变式说明"));

        LessonBlockDTO patched = service.getVersion(v3.versionId()).blocks().stream()
                .filter(block -> block.blockId().equals(codeBase.blockId())).findFirst().orElseThrow();
        assertEquals("> [AI 局部补丁优化] 补充循环不变式说明", patched.markdownContent());
        String html = service.renderPreviewHtml(v3.versionId());
        assertFalse(html.contains("<p>null</p>"));
        assertTrue(html.contains("<p>[AI 局部补丁优化] 补充循环不变式说明</p>"));
    }

    @Test
    void failedOrUnknownBlockPatchNeverCreatesAVersion() {
        VersionCommitResultDTO v2 = service.commitAndRenderHtml(
                "proj-badpatch", TestLessons.validCandidate(), "v2");

        BusinessException gateError = assertThrows(BusinessException.class,
                () -> service.applyPatch(v2.versionId(), new LessonPatchRequest(
                        v2.versionId(), "blk_kp_01", PatchMode.MANUAL, "   ")));
        assertEquals(ErrorCode.BAD_REQUEST, gateError.getErrorCode());
        assertTrue(gateError.getMessage().contains("CONTENT_NON_EMPTY"));
        assertTrue(gateError.getMessage().contains("blk_kp_01"));

        BusinessException missingBlock = assertThrows(BusinessException.class,
                () -> service.applyPatch(v2.versionId(), new LessonPatchRequest(
                        v2.versionId(), "blk_missing", PatchMode.MANUAL, "不会写进去")));
        assertEquals(ErrorCode.BLOCK_NOT_FOUND, missingBlock.getErrorCode());
        assertTrue(missingBlock.getMessage().contains("blk_missing"));

        List<LessonVersionSummaryDTO> versions = service.listProjectVersions("proj-badpatch");
        assertEquals(2, versions.size());
        assertEquals(v2.versionId(), versions.get(0).versionId());
    }

    @Test
    void seedVersionExposesGateAndCodeQueries() {
        List<LessonVersionSummaryDTO> versions = service.listProjectVersions("proj-seed");
        assertEquals(1, versions.size());

        String seedVersionId = "ver-demo-projseed";
        LessonVersionSummaryDTO seed = versions.get(0);
        assertEquals(seedVersionId, seed.versionId());
        assertEquals(1, seed.versionNo());
        assertEquals("lesson-proj-seed", seed.lessonId());
        assertNull(seed.parentVersionId());
        assertEquals("初始化示例版本 v1", seed.commitNote());
        assertEquals("/api/versions/" + seedVersionId + "/preview", seed.previewUrl());

        LessonSnapshotDTO snapshot = service.getVersion(seedVersionId);
        assertEquals("数据结构：单链表原理与遍历演示（初始示例版）", snapshot.title());
        assertEquals(6, snapshot.qualityGate().size());
        assertTrue(snapshot.qualityGate().stream().allMatch(item -> "PASS".equals(item.status())));
        assertEquals(List.of(), snapshot.glossary());

        List<CodeBlockDTO> codeBlocks = service.getCodeBlocks(seedVersionId);
        assertEquals(1, codeBlocks.size());
        CodeBlockDTO codeBlock = codeBlocks.get(0);
        assertEquals(seedVersionId, codeBlock.versionId());
        assertEquals("blk_code_01", codeBlock.blockId());
        assertEquals("python", codeBlock.language());
        assertTrue(codeBlock.sourceCode().contains("nums = [10, 20, 30, 40]"));
        assertEquals(codeBlock, service.getCodeBlock(seedVersionId, "blk_code_01").orElseThrow());
        assertTrue(service.getCodeBlock(seedVersionId, "blk_not_code").isEmpty());

        String html = service.renderPreviewHtml(seedVersionId);
        assertTrue(html.contains("数据结构：单链表原理与遍历演示（初始示例版）"));
        assertTrue(html.contains("data-gate=\"PASS\""));
    }

    @Test
    void nonHtmlExportAndMissingResourcesUseExistingErrorCodes() throws Exception {
        VersionCommitResultDTO commit = service.commitAndRenderHtml(
                "proj-docx", TestLessons.validCandidate(), "v2");
        LessonExportResponse docx = service.createExport(commit.versionId(), ExportFormat.DOCX);
        MockLessonVersionService.ExportArtifact artifact = service.getExportArtifact(docx.exportId());
        assertEquals("lesson-v2.docx", artifact.fileName());
        assertEquals("application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                artifact.contentType());
        try (var word = new org.apache.poi.xwpf.usermodel.XWPFDocument(
                new java.io.ByteArrayInputStream(artifact.bytes()))) {
            assertEquals(TestLessons.validCandidate().title(), word.getParagraphs().getFirst().getText());
        }
        var pptx = service.createExport(commit.versionId(), ExportFormat.PPTX);
        try (var slides = new org.apache.poi.xslf.usermodel.XMLSlideShow(
                new java.io.ByteArrayInputStream(service.getExportArtifact(pptx.exportId()).bytes()))) {
            assertTrue(slides.getSlides().size() > TestLessons.validCandidate().blocks().size());
        }

        BusinessException nullFormat = assertThrows(BusinessException.class,
                () -> service.createExport(commit.versionId(), null));
        assertEquals(ErrorCode.UNSUPPORTED_EXPORT_FORMAT, nullFormat.getErrorCode());
        assertEquals(40005, nullFormat.getErrorCode().getCode());

        BusinessException missingArtifact = assertThrows(BusinessException.class,
                () -> service.getExportArtifact("exp-missing"));
        assertEquals(ErrorCode.EXPORT_NOT_READY, missingArtifact.getErrorCode());

        BusinessException missingVersion = assertThrows(BusinessException.class,
                () -> service.getVersion("ver-missing"));
        assertEquals(ErrorCode.VERSION_NOT_FOUND, missingVersion.getErrorCode());
        assertEquals(ErrorCode.VERSION_NOT_FOUND, assertThrows(BusinessException.class,
                () -> service.renderPreviewHtml("ver-missing")).getErrorCode());
        assertEquals(ErrorCode.VERSION_NOT_FOUND, assertThrows(BusinessException.class,
                () -> service.getCodeBlocks("ver-missing")).getErrorCode());
        assertNotEquals(0, service.createExport(commit.versionId(), ExportFormat.PPTX)
                .exportId().length());
    }

    @Test
    void previewAndHtmlExportBothPreserveEscapedBlockCitations() {
        LessonBlockDTO base = TestLessons.knowledgeBlock();
        LessonBlockDTO citedKnowledge = new LessonBlockDTO(
                base.blockId(), base.blockType(), base.title(), base.markdownContent(),
                base.codePayload(),
                List.of("chunk-probe-428", "chunk-<script>window.__xss=9</script>"),
                base.sectionLabel(), base.calloutType(), base.exercisePayload(), base.terms());
        LessonCandidateDTO candidate = TestLessons.candidateWithBlocks(
                TestLessons.replaceBlock(TestLessons.validBlocks(), 1, citedKnowledge));
        VersionCommitResultDTO commit = service.commitAndRenderHtml(
                "proj-citations", candidate, "引用角标保留");

        String preview = service.renderPreviewHtml(commit.versionId());
        LessonExportResponse export = service.createExport(commit.versionId(), ExportFormat.HTML);
        MockLessonVersionService.ExportArtifact artifact = service.getExportArtifact(export.exportId());
        String exported = new String(artifact.bytes(), StandardCharsets.UTF_8);

        for (String html : List.of(preview, exported)) {
            assertTrue(html.contains("chunk-probe-428"));
            assertTrue(html.contains("<footer class=\"citations\" aria-label=\"证据引用\">"));
            assertTrue(html.contains("chunk-&lt;script&gt;window.__xss=9&lt;/script&gt;"));
            assertFalse(html.contains("<script>window.__xss=9</script>"));
        }
        assertArrayEquals(preview.getBytes(StandardCharsets.UTF_8), artifact.bytes());
    }

    @Test
    void gateFailuresNeverCreateVersions() {
        String projectId = "proj-gate-reject";
        List<LessonVersionSummaryDTO> before = service.listProjectVersions(projectId);
        assertEquals(1, before.size());
        String latestBefore = before.get(0).versionId();

        CodePayloadDTO validCode = TestLessons.codeBlock().codePayload();
        CodePayloadDTO blankLanguage = new CodePayloadDTO(
                "   ", validCode.sourceCode(), validCode.suggestedBreakpoints(),
                validCode.variants(), validCode.runCommandHint());

        assertCommitRejectedWithoutNewVersion(projectId, latestBefore,
                TestLessons.candidateWithBlocks(List.of(TestLessons.introBlock())),
                "CONTENT_NON_EMPTY", "KNOWLEDGE");
        assertCommitRejectedWithoutNewVersion(projectId, latestBefore,
                TestLessons.candidateWithBlocksAndObjectives(TestLessons.validBlocks(), List.of()),
                "TITLE_AND_OBJECTIVES", "学习目标为空");
        assertCommitRejectedWithoutNewVersion(projectId, latestBefore,
                TestLessons.candidateWithBlocks(TestLessons.replaceBlock(
                        TestLessons.validBlocks(), 2, TestLessons.codeBlockWithPayload(blankLanguage))),
                "CODE_AND_BREAKPOINT_VALID", "language");

        ExercisePayloadDTO duplicateKeys = new ExercisePayloadDTO(
                "1 + 1 = ?",
                List.of(new ExerciseOptionDTO("A", "2"), new ExerciseOptionDTO("A", "3")),
                "A", "1 + 1 等于 2。", "先计算");
        assertCommitRejectedWithoutNewVersion(projectId, latestBefore,
                TestLessons.candidateWithBlocks(TestLessons.replaceBlock(
                        TestLessons.validBlocks(), 3, TestLessons.exerciseBlockWithPayload(duplicateKeys))),
                "EXERCISE_COMPLETE", "重复");
    }

    private void assertCommitRejectedWithoutNewVersion(
            String projectId, String latestVersionIdBefore, LessonCandidateDTO candidate,
            String expectedRule, String expectedMessagePart) {
        BusinessException error = assertThrows(BusinessException.class,
                () -> service.commitAndRenderHtml(projectId, candidate, "不应生成版本"));
        assertEquals(ErrorCode.BAD_REQUEST, error.getErrorCode());
        assertTrue(error.getMessage().contains(expectedRule));
        assertTrue(error.getMessage().contains(expectedMessagePart));

        Map<?, ?> detail = assertInstanceOf(Map.class, error.getDetail());
        assertTrue(((List<?>) detail.get("failedRules")).contains(expectedRule));

        List<LessonVersionSummaryDTO> after = service.listProjectVersions(projectId);
        assertEquals(1, after.size());
        assertEquals(latestVersionIdBefore, after.get(0).versionId());
    }

    private record CreateCall(String projectId, TaskType type, String message) {
    }

    private record UpdateCall(String taskId, TaskStatus status, int progress, String message, Object payload) {
    }

    private static final class RecordingTaskEventPublisher implements TaskEventPublisher {

        private final List<CreateCall> created = new ArrayList<>();
        private final List<UpdateCall> updates = new ArrayList<>();
        private int sequence;

        @Override
        public String createTask(String projectId, TaskType type, String initMessage) {
            sequence++;
            created.add(new CreateCall(projectId, type, initMessage));
            return "task-" + sequence;
        }

        @Override
        public void updateProgress(String taskId, TaskStatus status, int progress, String message, Object payload) {
            updates.add(new UpdateCall(taskId, status, progress, message, payload));
        }
    }
}
