package com.teacherai.block4.service;

import com.teacherai.block4.render.LessonHtmlRenderer;
import com.teacherai.block4.validator.LessonQualityGateValidator;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.IdGenerator;
import com.teacherai.contract.lesson.BlockType;
import com.teacherai.contract.lesson.CodeBlockDTO;
import com.teacherai.contract.lesson.ExportFormat;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.lesson.LessonCandidateDTO;
import com.teacherai.contract.lesson.LessonCodeQueryService;
import com.teacherai.contract.lesson.LessonExportResponse;
import com.teacherai.contract.lesson.LessonPatchRequest;
import com.teacherai.contract.lesson.LessonSnapshotDTO;
import com.teacherai.contract.lesson.LessonSnapshotQueryService;
import com.teacherai.contract.lesson.LessonVersionService;
import com.teacherai.contract.lesson.LessonVersionSummaryDTO;
import com.teacherai.contract.lesson.PatchMode;
import com.teacherai.contract.lesson.QualityGateItemDTO;
import com.teacherai.contract.lesson.TermGlossDTO;
import com.teacherai.contract.lesson.ValidationResultDTO;
import com.teacherai.contract.lesson.VersionCommitResultDTO;
import com.teacherai.contract.task.TaskEventPublisher;
import com.teacherai.contract.task.TaskStatus;
import com.teacherai.contract.task.TaskType;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Shared validation, patching, rendering and export workflow. */
public abstract class LessonService implements LessonVersionService, LessonCodeQueryService, LessonSnapshotQueryService {
    protected abstract List<LessonSnapshotDTO> versions(String projectId);
    protected abstract LessonSnapshotDTO findVersion(String versionId);
    protected abstract void store(LessonSnapshotDTO snapshot);
    protected abstract void saveExport(String id, ExportArtifact artifact);
    protected abstract ExportArtifact findExport(String id);
    protected abstract String rewrite(LessonSnapshotDTO base, LessonBlockDTO block, String instruction);

    /** 局部 AI 改写结果：除新正文外，可按需提供目标块同步标题及跨块一致性复核提示。 */
    protected record RewriteResult(String markdownContent, String suggestedTitle, String consistencyNote) {
    }

    protected RewriteResult rewriteBlock(LessonSnapshotDTO base, LessonBlockDTO block, String instruction) {
        return new RewriteResult(rewrite(base, block, instruction), null, null);
    }

    protected LessonSnapshotDTO latest(String projectId) {
        List<LessonSnapshotDTO> list = versions(projectId);
        return list.isEmpty() ? null : list.getLast();
    }

    private final TaskEventPublisher taskEventPublisher;
    protected final LessonQualityGateValidator qualityGateValidator;
    private final LessonHtmlRenderer htmlRenderer;

    protected LessonService(TaskEventPublisher taskEventPublisher,
                            LessonQualityGateValidator qualityGateValidator,
                            LessonHtmlRenderer htmlRenderer) {
        this.taskEventPublisher = taskEventPublisher;
        this.qualityGateValidator = qualityGateValidator;
        this.htmlRenderer = htmlRenderer;
    }

    @Override
    public ValidationResultDTO validateCandidate(LessonCandidateDTO candidate) {
        List<QualityGateItemDTO> items = qualityGateValidator.validate(candidate);
        List<String> errors = items.stream()
                .filter(item -> "FAIL".equals(item.status()))
                .map(item -> item.ruleId() + ": " + item.message()
                        + (item.fixHint() == null || item.fixHint().isBlank()
                        ? "" : "（修复建议：" + item.fixHint() + "）"))
                .toList();
        return errors.isEmpty() ? ValidationResultDTO.ok() : ValidationResultDTO.fail(errors);
    }

    @Override
    public VersionCommitResultDTO commitAndRenderHtml(String projectId, LessonCandidateDTO candidate, String commitNote) {
        return commitSnapshot(projectId, candidate, commitNote, latest(projectId));
    }

    @Override
    public Optional<LessonSnapshotDTO> findVersionSnapshot(String versionId) {
        return Optional.ofNullable(findVersion(versionId));
    }

    @Override
    public Optional<LessonSnapshotDTO> findLatestVersionSnapshot(String projectId) {
        return Optional.ofNullable(latest(projectId));
    }

    @Override
    public List<LessonVersionSummaryDTO> listProjectVersionsReadOnly(String projectId) {
        return listProjectVersions(projectId);
    }

    public List<LessonVersionSummaryDTO> listProjectVersions(String projectId) {
        List<LessonSnapshotDTO> list = versions(projectId);
        return list.stream()
                .sorted(Comparator.comparingInt(LessonSnapshotDTO::versionNo).reversed())
                .map(s -> new LessonVersionSummaryDTO(
                        s.versionId(), s.projectId(), s.lessonId(), s.versionNo(),
                        s.parentVersionId(), s.title(), s.commitNote(), s.previewUrl(), s.createdAt()
                ))
                .toList();
    }

    public LessonSnapshotDTO getVersion(String versionId) {
        LessonSnapshotDTO snapshot = findVersion(versionId);
        if (snapshot == null) {
            throw new BusinessException(ErrorCode.VERSION_NOT_FOUND, "课时版本不存在: " + versionId);
        }
        return snapshot;
    }

    protected static BusinessException conflict(LessonSnapshotDTO latest) {
        return new BusinessException(
                ErrorCode.VERSION_CONFLICT,
                "基准版本已过期：当前最新版本为 v" + latest.versionNo() + " (" + latest.versionId() + ")，请刷新后重试",
                Map.of("latestVersionId", latest.versionId(), "latestVersionNo", latest.versionNo())
        );
    }

    public VersionCommitResultDTO applyPatch(String versionId, LessonPatchRequest req) {
        LessonSnapshotDTO base = getVersion(versionId);
        LessonSnapshotDTO latest = latest(base.projectId());
        if (!latest.versionId().equals(base.versionId()) || !versionId.equals(req.baseVersionId())) {
            throw conflict(latest);
        }

        boolean found = false;
        String consistencyNote = null;
        boolean titleSynced = false;
        List<LessonBlockDTO> updatedBlocks = new ArrayList<>();
        for (LessonBlockDTO b : base.blocks()) {
            if (b.blockId().equals(req.blockId())) {
                found = true;
                String newMarkdown;
                String newTitle = b.title();
                if (req.mode() == PatchMode.MANUAL) {
                    newMarkdown = req.instructionOrContent();
                } else {
                    RewriteResult rewritten = rewriteBlock(base, b, req.instructionOrContent());
                    newMarkdown = rewritten.markdownContent();
                    if (rewritten.suggestedTitle() != null && !rewritten.suggestedTitle().isBlank()
                            && !rewritten.suggestedTitle().trim().equals(b.title())) {
                        newTitle = rewritten.suggestedTitle().trim();
                        titleSynced = true;
                    }
                    if (rewritten.consistencyNote() != null && !rewritten.consistencyNote().isBlank()) {
                        consistencyNote = rewritten.consistencyNote().trim();
                    }
                }
                // 完整保留互动课时扩展字段（sectionLabel / calloutType / exercisePayload / terms），避免局部修订丢失元数据
                updatedBlocks.add(new LessonBlockDTO(
                        b.blockId(),
                        b.blockType(),
                        newTitle,
                        newMarkdown,
                        b.codePayload(),
                        b.citedChunkIds(),
                        b.sectionLabel(),
                        b.calloutType(),
                        b.exercisePayload(),
                        b.terms()
                ));
            } else {
                updatedBlocks.add(b);
            }
        }
        if (!found) {
            throw new BusinessException(ErrorCode.BLOCK_NOT_FOUND, "未找到目标块: " + req.blockId());
        }

        LessonCandidateDTO nextCandidate = new LessonCandidateDTO(
                base.title(), base.learningObjectives(), base.targetAudience(), base.durationMinutes(), updatedBlocks
        );
        latest = latest(base.projectId());
        if (!latest.versionId().equals(versionId)) {
            throw conflict(latest);
        }
        StringBuilder note = new StringBuilder("局部修改块 [").append(req.blockId()).append("] (").append(req.mode()).append(")");
        if (titleSynced) {
            note.append(" · 已同步块标题");
        }
        if (consistencyNote != null) {
            note.append(" · 复核提示：").append(consistencyNote);
        }
        return commitSnapshot(base.projectId(), nextCandidate, note.toString(), base);
    }

    /** 回滚/撤销到指定历史版本：基于不可变历史快照创建一个全新最新版本，绝不篡改已发布历史版本。 */
    public VersionCommitResultDTO restoreVersion(String targetVersionId) {
        LessonSnapshotDTO target = getVersion(targetVersionId);
        LessonSnapshotDTO latest = latest(target.projectId());
        LessonCandidateDTO candidate = new LessonCandidateDTO(
                target.title(),
                target.learningObjectives(),
                target.targetAudience(),
                target.durationMinutes(),
                target.blocks()
        );
        return commitSnapshot(target.projectId(), candidate, "回滚恢复至 v" + target.versionNo(), latest);
    }

    public String renderPreviewHtml(String versionId) {
        return htmlRenderer.render(getVersion(versionId));
    }

    public LessonExportResponse createExport(String versionId, ExportFormat format) {
        if (format == null) {
            throw new BusinessException(ErrorCode.UNSUPPORTED_EXPORT_FORMAT);
        }
        LessonSnapshotDTO snapshot = getVersion(versionId);
        String exportId = IdGenerator.prefixed("exp-", 10);
        String taskId = taskEventPublisher.createTask(snapshot.projectId(), TaskType.EXPORT,
                "开始导出 " + format + " 课件（v" + snapshot.versionNo() + "）");

        String fileName = "lesson-v" + snapshot.versionNo() + "." + format.name().toLowerCase();
        byte[] content;
        try {
            content = format == ExportFormat.HTML
                    ? htmlRenderer.render(snapshot).getBytes(StandardCharsets.UTF_8)
                    : OfficeRenderer.render(snapshot, format);
            saveExport(exportId, new ExportArtifact(snapshot.projectId(), fileName, mimeType(format), content));
        } catch (Exception failure) {
            taskEventPublisher.updateProgress(taskId, TaskStatus.FAILED, 100, "课件导出失败", Map.of());
            throw new IllegalStateException("课件导出失败", failure);
        }
        String downloadUrl = "/api/exports/" + exportId + "/download";
        taskEventPublisher.updateProgress(taskId, TaskStatus.SUCCEEDED, 100,
                format + " 课件导出完成", Map.of("exportId", exportId, "downloadUrl", downloadUrl, "format", format.name()));
        return new LessonExportResponse(exportId, taskId, "SUCCEEDED", downloadUrl);
    }

    private static String mimeType(ExportFormat format) {
        return switch (format) {
            case HTML -> "text/html; charset=UTF-8";
            case DOCX -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case PPTX -> "application/vnd.openxmlformats-officedocument.presentationml.presentation";
        };
    }

    public ExportArtifact getExportArtifact(String exportId) {
        ExportArtifact artifact = findExport(exportId);
        if (artifact == null) {
            throw new BusinessException(ErrorCode.EXPORT_NOT_READY, "导出产物不存在或尚未就绪: " + exportId);
        }
        return artifact;
    }

    @Override
    public List<CodeBlockDTO> getCodeBlocks(String versionId) {
        LessonSnapshotDTO s = getVersion(versionId);
        return s.blocks().stream()
                .filter(b -> b.blockType() == BlockType.CODE && b.codePayload() != null)
                .map(b -> new CodeBlockDTO(s.versionId(), b.blockId(), b.title(),
                        b.codePayload().language(), b.codePayload().sourceCode()))
                .toList();
    }

    @Override
    public Optional<CodeBlockDTO> getCodeBlock(String versionId, String blockId) {
        return getCodeBlocks(versionId).stream()
                .filter(cb -> cb.blockId().equals(blockId))
                .findFirst();
    }

    private VersionCommitResultDTO commitSnapshot(String projectId,
                                                  LessonCandidateDTO candidate,
                                                  String commitNote, LessonSnapshotDTO latest) {
        List<QualityGateItemDTO> qualityGate = qualityGateValidator.validateOrThrow(candidate);
        List<TermGlossDTO> glossary = aggregateGlossary(candidate.blocks());
        int nextNo = latest == null ? 1 : latest.versionNo() + 1;
        String lessonId = latest == null ? "lesson-" + projectId : latest.lessonId();
        String parentId = latest == null ? null : latest.versionId();
        String versionId = IdGenerator.prefixed("ver-", 10);
        Instant now = Instant.now();
        String previewUrl = "/api/versions/" + versionId + "/preview";

        LessonSnapshotDTO snapshot = new LessonSnapshotDTO(
                versionId, projectId, lessonId, nextNo, parentId,
                candidate.title(),
                candidate.learningObjectives() == null ? List.of() : candidate.learningObjectives(),
                candidate.blocks() == null ? List.of() : candidate.blocks(),
                previewUrl,
                commitNote == null ? "提交新版本 v" + nextNo : commitNote,
                now,
                glossary,
                qualityGate,
                candidate.durationMinutes(),
                candidate.targetAudience()
        );
        store(snapshot);

        return new VersionCommitResultDTO(versionId, lessonId, nextNo, parentId, previewUrl, snapshot.commitNote(), now);
    }

    /**
     * Merges the terms declared on all blocks into one ordered, de-duplicated
     * glossary. The first non-blank definition for each term wins.
     */
    protected static List<TermGlossDTO> aggregateGlossary(List<LessonBlockDTO> blocks) {
        if (blocks == null || blocks.isEmpty()) {
            return List.of();
        }
        Map<String, TermGlossDTO> merged = new LinkedHashMap<>();
        for (LessonBlockDTO block : blocks) {
            if (block == null || block.terms() == null) {
                continue;
            }
            for (TermGlossDTO term : block.terms()) {
                if (term == null || isBlank(term.term())) {
                    continue;
                }
                String key = term.term().trim();
                TermGlossDTO existing = merged.get(key);
                if (existing == null) {
                    merged.put(key, new TermGlossDTO(key, term.formalDef(), term.plainAnalogy()));
                } else {
                    String formalDef = isBlank(existing.formalDef()) ? term.formalDef() : existing.formalDef();
                    String plainAnalogy = isBlank(existing.plainAnalogy()) ? term.plainAnalogy() : existing.plainAnalogy();
                    merged.put(key, new TermGlossDTO(key, formalDef, plainAnalogy));
                }
            }
        }
        return List.copyOf(merged.values());
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    public record ExportArtifact(String projectId, String fileName, String contentType, byte[] bytes) {
    }
}
