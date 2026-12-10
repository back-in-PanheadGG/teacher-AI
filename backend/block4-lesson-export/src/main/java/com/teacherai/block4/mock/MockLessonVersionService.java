package com.teacherai.block4.mock;

import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.lesson.BlockType;
import com.teacherai.contract.lesson.CodeBlockDTO;
import com.teacherai.contract.lesson.CodePayloadDTO;
import com.teacherai.contract.lesson.ExportFormat;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.lesson.LessonCandidateDTO;
import com.teacherai.contract.lesson.LessonCodeQueryService;
import com.teacherai.contract.lesson.LessonExportResponse;
import com.teacherai.contract.lesson.LessonPatchRequest;
import com.teacherai.contract.lesson.LessonSnapshotDTO;
import com.teacherai.contract.lesson.LessonVersionService;
import com.teacherai.contract.lesson.LessonVersionSummaryDTO;
import com.teacherai.contract.lesson.PatchMode;
import com.teacherai.contract.lesson.ValidationResultDTO;
import com.teacherai.contract.lesson.VersionCommitResultDTO;
import com.teacherai.contract.task.TaskEventPublisher;
import com.teacherai.contract.task.TaskStatus;
import com.teacherai.contract.task.TaskType;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 区块 4 Mock 实现：同时实现 LessonVersionService 与 LessonCodeQueryService，
 * 演示不可变版本快照（v1 -> v2）、40901 基准版本冲突拦截、HTML 预览渲染与导出下载。
 */
@Service
@ConditionalOnProperty(name = "teacherai.mock.block4-lesson", havingValue = "true", matchIfMissing = true)
public class MockLessonVersionService implements LessonVersionService, LessonCodeQueryService {

    private final TaskEventPublisher taskEventPublisher;
    private final ConcurrentHashMap<String, CopyOnWriteArrayList<LessonSnapshotDTO>> versionsByProject = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, LessonSnapshotDTO> versionById = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ExportArtifact> exports = new ConcurrentHashMap<>();

    public MockLessonVersionService(TaskEventPublisher taskEventPublisher) {
        this.taskEventPublisher = taskEventPublisher;
    }

    @Override
    public ValidationResultDTO validateCandidate(LessonCandidateDTO candidate) {
        List<String> errors = new ArrayList<>();
        if (candidate == null) {
            return ValidationResultDTO.fail(List.of("candidate 不能为空"));
        }
        if (candidate.title() == null || candidate.title().isBlank()) {
            errors.add("课时标题不能为空");
        }
        if (candidate.blocks() == null || candidate.blocks().isEmpty()) {
            errors.add("课时内容块列表不能为空");
        } else {
            Set<String> ids = new HashSet<>();
            boolean hasKnowledge = false;
            for (LessonBlockDTO b : candidate.blocks()) {
                if (b.blockId() == null || b.blockId().isBlank()) {
                    errors.add("存在空的 blockId");
                } else if (!ids.add(b.blockId())) {
                    errors.add("重复的 blockId: " + b.blockId());
                }
                if (b.blockType() == BlockType.KNOWLEDGE) {
                    hasKnowledge = true;
                }
                if (b.blockType() == BlockType.CODE && (b.codePayload() == null
                        || b.codePayload().sourceCode() == null || b.codePayload().sourceCode().isBlank())) {
                    errors.add("CODE 块缺少源码: " + b.blockId());
                }
            }
            if (!hasKnowledge) {
                errors.add("至少需要包含一个 KNOWLEDGE 知识点块");
            }
        }
        return errors.isEmpty() ? ValidationResultDTO.ok() : ValidationResultDTO.fail(errors);
    }

    @Override
    public synchronized VersionCommitResultDTO commitAndRenderHtml(String projectId, LessonCandidateDTO candidate, String commitNote) {
        ValidationResultDTO validation = validateCandidate(candidate);
        if (!validation.valid()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "课时校验不通过: " + String.join("; ", validation.errors()));
        }
        CopyOnWriteArrayList<LessonSnapshotDTO> list = ensureProjectSeed(projectId);
        LessonSnapshotDTO latest = list.isEmpty() ? null : list.get(list.size() - 1);
        int nextNo = latest == null ? 1 : latest.versionNo() + 1;
        String lessonId = latest == null ? "lesson-" + projectId : latest.lessonId();
        String parentId = latest == null ? null : latest.versionId();
        String versionId = "ver-" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        Instant now = Instant.now();
        String previewUrl = "/api/versions/" + versionId + "/preview";

        LessonSnapshotDTO snapshot = new LessonSnapshotDTO(
                versionId, projectId, lessonId, nextNo, parentId,
                candidate.title(),
                candidate.learningObjectives() == null ? List.of() : candidate.learningObjectives(),
                candidate.blocks(),
                previewUrl,
                commitNote == null ? "提交新版本 v" + nextNo : commitNote,
                now
        );
        list.add(snapshot);
        versionById.put(versionId, snapshot);

        return new VersionCommitResultDTO(versionId, lessonId, nextNo, parentId, previewUrl, snapshot.commitNote(), now);
    }

    public List<LessonVersionSummaryDTO> listProjectVersions(String projectId) {
        CopyOnWriteArrayList<LessonSnapshotDTO> list = ensureProjectSeed(projectId);
        return list.stream()
                .sorted(Comparator.comparingInt(LessonSnapshotDTO::versionNo).reversed())
                .map(s -> new LessonVersionSummaryDTO(
                        s.versionId(), s.projectId(), s.lessonId(), s.versionNo(),
                        s.parentVersionId(), s.title(), s.commitNote(), s.previewUrl(), s.createdAt()
                ))
                .toList();
    }

    public LessonSnapshotDTO getVersion(String versionId) {
        LessonSnapshotDTO snapshot = versionById.get(versionId);
        if (snapshot == null) {
            throw new BusinessException(ErrorCode.VERSION_NOT_FOUND, "课时版本不存在: " + versionId);
        }
        return snapshot;
    }

    public synchronized VersionCommitResultDTO applyPatch(String versionId, LessonPatchRequest req) {
        LessonSnapshotDTO base = getVersion(req.baseVersionId() != null ? req.baseVersionId() : versionId);
        CopyOnWriteArrayList<LessonSnapshotDTO> list = ensureProjectSeed(base.projectId());
        LessonSnapshotDTO latest = list.get(list.size() - 1);
        if (!latest.versionId().equals(base.versionId())) {
            throw new BusinessException(
                    ErrorCode.VERSION_CONFLICT,
                    "基准版本已过期：当前最新版本为 v" + latest.versionNo() + " (" + latest.versionId() + ")，请刷新后重试",
                    Map.of("latestVersionId", latest.versionId(), "latestVersionNo", latest.versionNo())
            );
        }

        boolean found = false;
        List<LessonBlockDTO> updatedBlocks = new ArrayList<>();
        for (LessonBlockDTO b : base.blocks()) {
            if (b.blockId().equals(req.blockId())) {
                found = true;
                String newMarkdown = req.mode() == PatchMode.MANUAL
                        ? req.instructionOrContent()
                        : b.markdownContent() + "\n\n> [AI 局部补丁优化] " + req.instructionOrContent();
                updatedBlocks.add(new LessonBlockDTO(
                        b.blockId(), b.blockType(), b.title(), newMarkdown, b.codePayload(), b.citedChunkIds()
                ));
            } else {
                updatedBlocks.add(b);
            }
        }
        if (!found) {
            throw new BusinessException(ErrorCode.BLOCK_NOT_FOUND, "未找到目标块: " + req.blockId());
        }

        LessonCandidateDTO nextCandidate = new LessonCandidateDTO(
                base.title(), base.learningObjectives(), "大二计算机专业", 45, updatedBlocks
        );
        return commitAndRenderHtml(base.projectId(), nextCandidate,
                "局部修改块 [" + req.blockId() + "] (" + req.mode() + ")");
    }

    public String renderPreviewHtml(String versionId) {
        LessonSnapshotDTO s = getVersion(versionId);
        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html><html lang='zh-CN'><head><meta charset='UTF-8'>")
                .append("<title>").append(escapeHtml(s.title())).append("</title>")
                .append("<style>body{font-family:system-ui,-apple-system,sans-serif;max-width:860px;margin:24px auto;padding:0 16px;color:#1f2937;line-height:1.7;}")
                .append("header{border-bottom:2px solid #409eff;padding-bottom:12px;margin-bottom:20px;}")
                .append(".meta{font-size:13px;color:#6b7280;}")
                .append(".block{border:1px solid #e5e7eb;border-radius:8px;padding:16px;margin-bottom:16px;background:#fff;}")
                .append(".tag{display:inline-block;padding:2px 8px;border-radius:4px;font-size:12px;background:#ecf5ff;color:#409eff;margin-right:8px;}")
                .append("pre{background:#111827;color:#f3f4f6;padding:12px;border-radius:6px;overflow-x:auto;}")
                .append(".cite{font-size:12px;color:#059669;margin-top:8px;}</style></head><body>");
        sb.append("<header><h1>").append(escapeHtml(s.title())).append("</h1>")
                .append("<div class='meta'>版本：v").append(s.versionNo())
                .append(" ｜ 版本号 ID：").append(escapeHtml(s.versionId()))
                .append(" ｜ 提交备注：").append(escapeHtml(s.commitNote())).append("</div></header>");

        if (s.learningObjectives() != null && !s.learningObjectives().isEmpty()) {
            sb.append("<section class='block'><h3>教学目标</h3><ul>");
            for (String obj : s.learningObjectives()) {
                sb.append("<li>").append(escapeHtml(obj)).append("</li>");
            }
            sb.append("</ul></section>");
        }

        for (LessonBlockDTO b : s.blocks()) {
            sb.append("<section class='block'>")
                    .append("<div><span class='tag'>").append(b.blockType()).append("</span>")
                    .append("<code>").append(escapeHtml(b.blockId())).append("</code></div>")
                    .append("<h2>").append(escapeHtml(b.title())).append("</h2>")
                    .append("<p style='white-space:pre-wrap'>").append(escapeHtml(b.markdownContent())).append("</p>");
            if (b.codePayload() != null && b.codePayload().sourceCode() != null) {
                sb.append("<pre><code>").append(escapeHtml(b.codePayload().sourceCode())).append("</code></pre>");
            }
            if (b.citedChunkIds() != null && !b.citedChunkIds().isEmpty()) {
                sb.append("<div class='cite'>证据引用：").append(escapeHtml(String.join(", ", b.citedChunkIds()))).append("</div>");
            }
            sb.append("</section>");
        }
        sb.append("</body></html>");
        return sb.toString();
    }

    public LessonExportResponse createExport(String versionId, ExportFormat format) {
        if (format == null) {
            throw new BusinessException(ErrorCode.UNSUPPORTED_EXPORT_FORMAT);
        }
        LessonSnapshotDTO snapshot = getVersion(versionId);
        String exportId = "exp-" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String taskId = taskEventPublisher.createTask(snapshot.projectId(), TaskType.EXPORT,
                "开始导出 " + format + " 课件（v" + snapshot.versionNo() + "）");

        String fileName = "lesson-v" + snapshot.versionNo() + "." + format.name().toLowerCase();
        String content = format == ExportFormat.HTML
                ? renderPreviewHtml(versionId)
                : "[Mock " + format + " 导出占位文件]\n标题: " + snapshot.title()
                + "\n版本: v" + snapshot.versionNo() + "\n说明: 区块 4 正式接入 Apache POI 后将输出真实 " + format + " 二进制文件。\n";
        String contentType = switch (format) {
            case HTML -> "text/html; charset=UTF-8";
            case DOCX -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case PPTX -> "application/vnd.openxmlformats-officedocument.presentationml.presentation";
        };
        exports.put(exportId, new ExportArtifact(fileName, contentType, content.getBytes(StandardCharsets.UTF_8)));

        String downloadUrl = "/api/exports/" + exportId + "/download";
        taskEventPublisher.updateProgress(taskId, TaskStatus.SUCCEEDED, 100,
                format + " 课件导出完成", Map.of("exportId", exportId, "downloadUrl", downloadUrl, "format", format.name()));
        return new LessonExportResponse(exportId, taskId, "SUCCEEDED", downloadUrl);
    }

    public ExportArtifact getExportArtifact(String exportId) {
        ExportArtifact artifact = exports.get(exportId);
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

    private CopyOnWriteArrayList<LessonSnapshotDTO> ensureProjectSeed(String projectId) {
        return versionsByProject.computeIfAbsent(projectId, pid -> {
            CopyOnWriteArrayList<LessonSnapshotDTO> list = new CopyOnWriteArrayList<>();
            String versionId = "ver-demo-" + pid.replaceAll("[^a-zA-Z0-9]", "");
            String pyCode = """
                    nums = [10, 20, 30, 40]
                    total = 0
                    for i, val in enumerate(nums):
                        total = total + val
                        print(f"step {i}: val={val}, total={total}")
                    print("final total =", total)
                    """.strip();
            LessonSnapshotDTO v1 = new LessonSnapshotDTO(
                    versionId,
                    pid,
                    "lesson-" + pid,
                    1,
                    null,
                    "数据结构：单链表原理与遍历演示（初始示例版）",
                    List.of("理解单链表结点的指针串联机制", "掌握链表遍历与累加调试方法"),
                    List.of(
                            new LessonBlockDTO("blk_intro_01", BlockType.INTRO, "一、课堂导入",
                                    "通过动态内存分配案例引入链式存储结构，对比数组与链表的适用场景。", null, List.of("chunk-demo-01")),
                            new LessonBlockDTO("blk_kp_01", BlockType.KNOWLEDGE, "二、单链表核心操作",
                                    "单链表插入结点时务必遵守先连后继、再改前驱的原则（s.next = p.next; p.next = s），防止断链。", null, List.of("chunk-demo-02")),
                            new LessonBlockDTO("blk_code_01", BlockType.CODE, "三、Python 累加遍历代码互动",
                                    "请在「代码互动调试」标签页中点击第 3~4 行设置断点并单步观察 i、val、total 变量变化。",
                                    new CodePayloadDTO("python", pyCode), List.of("chunk-demo-03")),
                            new LessonBlockDTO("blk_summary_01", BlockType.SUMMARY, "四、课堂总结",
                                    "回顾单链表时间复杂度：随机访问 O(n)，已知位置插删 O(1)。", null, List.of("chunk-demo-03"))
                    ),
                    "/api/versions/" + versionId + "/preview",
                    "初始化示例版本 v1",
                    Instant.now()
            );
            list.add(v1);
            versionById.put(versionId, v1);
            return list;
        });
    }

    private String escapeHtml(String text) {
        if (text == null) return "";
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    public record ExportArtifact(String fileName, String contentType, byte[] bytes) {}
}
