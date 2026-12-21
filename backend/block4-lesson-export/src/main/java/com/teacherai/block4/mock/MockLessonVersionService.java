package com.teacherai.block4.mock;

import com.teacherai.block4.service.LessonService;
import com.teacherai.block4.render.LessonHtmlRenderer;
import com.teacherai.block4.validator.LessonQualityGateValidator;
import com.teacherai.contract.lesson.BlockType;
import com.teacherai.contract.lesson.CodePayloadDTO;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.lesson.LessonCandidateDTO;
import com.teacherai.contract.lesson.LessonCodeQueryService;
import com.teacherai.contract.lesson.LessonPatchRequest;
import com.teacherai.contract.lesson.LessonSnapshotDTO;
import com.teacherai.contract.lesson.LessonVersionService;
import com.teacherai.contract.lesson.QualityGateItemDTO;
import com.teacherai.contract.lesson.VersionCommitResultDTO;
import com.teacherai.contract.task.TaskEventPublisher;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 区块 4 Mock 版本管理与导出核心服务：同时实现 {@link LessonVersionService} 与 {@link LessonCodeQueryService}。
 *
 * <p>核心能力拆分清晰：质量闸门委托 {@link LessonQualityGateValidator}，HTML 渲染委托 {@link LessonHtmlRenderer}，
 * 本类聚焦不可变版本快照（v1 -> v2）、40901 基准版本乐观锁检测、块级无损补丁与导出产物管理。</p>
 */
@Service
@ConditionalOnProperty(name = "teacherai.mock.block4-lesson", havingValue = "true", matchIfMissing = true)
public class MockLessonVersionService extends LessonService {

    private final ConcurrentHashMap<String, CopyOnWriteArrayList<LessonSnapshotDTO>> versionsByProject = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, LessonSnapshotDTO> versionById = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ExportArtifact> exports = new ConcurrentHashMap<>();

    public MockLessonVersionService(TaskEventPublisher taskEventPublisher,
                                    LessonQualityGateValidator qualityGateValidator,
                                    LessonHtmlRenderer htmlRenderer) {
        super(taskEventPublisher, qualityGateValidator, htmlRenderer);
    }

    @Override public synchronized VersionCommitResultDTO applyPatch(String id, LessonPatchRequest request) {
        return super.applyPatch(id, request);
    }

    @Override public synchronized VersionCommitResultDTO commitAndRenderHtml(String id, LessonCandidateDTO candidate, String note) {
        return super.commitAndRenderHtml(id, candidate, note);
    }

    @Override protected List<LessonSnapshotDTO> versions(String projectId) {
        return ensureProjectSeed(projectId);
    }

    @Override protected LessonSnapshotDTO findVersion(String id) { return versionById.get(id); }

    @Override protected void store(LessonSnapshotDTO snapshot) {
        versionById.put(snapshot.versionId(), snapshot);
        ensureProjectSeed(snapshot.projectId()).add(snapshot);
    }

    @Override protected void saveExport(String id, ExportArtifact artifact) { exports.put(id, artifact); }
    @Override protected ExportArtifact findExport(String id) { return exports.get(id); }

    @Override protected String rewrite(LessonSnapshotDTO base, LessonBlockDTO block, String instruction) {
        String existing = block.markdownContent();
        String note = "> [AI 局部补丁优化] " + instruction;
        return existing == null || existing.isBlank() ? note : existing + "\n\n" + note;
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
            String title = "数据结构：单链表原理与遍历演示（初始示例版）";
            List<String> objectives = List.of(
                    "理解单链表结点的指针串联机制",
                    "掌握链表遍历与累加调试方法"
            );
            List<LessonBlockDTO> blocks = List.of(
                    new LessonBlockDTO("blk_intro_01", BlockType.INTRO, "一、课堂导入",
                            "通过动态内存分配案例引入链式存储结构，对比数组与链表的适用场景。", null, List.of("chunk-demo-01")),
                    new LessonBlockDTO("blk_kp_01", BlockType.KNOWLEDGE, "二、单链表核心操作",
                            "单链表插入结点时务必遵守先连后继、再改前驱的原则（s.next = p.next; p.next = s），防止断链。", null, List.of("chunk-demo-02")),
                    new LessonBlockDTO("blk_code_01", BlockType.CODE, "三、Python 累加遍历代码互动",
                            "请在「代码互动调试」标签页中点击第 3~4 行设置断点并单步观察 i、val、total 变量变化。",
                            new CodePayloadDTO("python", pyCode), List.of("chunk-demo-03")),
                    new LessonBlockDTO("blk_summary_01", BlockType.SUMMARY, "四、课堂总结",
                            "回顾单链表时间复杂度：随机访问 O(n)，已知位置插删 O(1)。", null, List.of("chunk-demo-03"))
            );
            List<QualityGateItemDTO> seedGate = qualityGateValidator.validate(
                    new LessonCandidateDTO(title, objectives, null, null, blocks));
            LessonSnapshotDTO v1 = new LessonSnapshotDTO(
                    versionId,
                    pid,
                    "lesson-" + pid,
                    1,
                    null,
                    title,
                    objectives,
                    blocks,
                    "/api/versions/" + versionId + "/preview",
                    "初始化示例版本 v1",
                    Instant.now(),
                    aggregateGlossary(blocks),
                    seedGate
            );
            list.add(v1);
            versionById.put(versionId, v1);
            return list;
        });
    }

}
