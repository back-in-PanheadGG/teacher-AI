package com.teacherai.block4.service;

import com.teacherai.block4.render.LessonHtmlRenderer;
import com.teacherai.block4.validator.LessonQualityGateValidator;
import com.teacherai.contract.lesson.BlockType;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.lesson.LessonCandidateDTO;
import com.teacherai.contract.lesson.LessonPatchRequest;
import com.teacherai.contract.lesson.LessonSnapshotDTO;
import com.teacherai.contract.lesson.PatchMode;
import com.teacherai.contract.lesson.VersionCommitResultDTO;
import com.teacherai.contract.task.TaskEventPublisher;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** B6 回归测试：局部修改时提供上下文一致性校验、按需同步目标块标题，且不擅自改写其他块与历史版本。 */
class LessonConsistencyPatchTest {

    @Test
    void aiPatchSyncsTargetBlockTitleAndSurfacesConsistencyNoteWithoutMutatingOtherBlocksOrHistory() {
        var service = new InMemoryConsistencyLessonService();
        LessonCandidateDTO initial = new LessonCandidateDTO(
                "二分查找：循环边界与返回值",
                List.of("掌握闭区间循环条件", "理解未找到时返回 -1"),
                "大二学生", 30,
                List.of(
                        new LessonBlockDTO("blk_intro_01", BlockType.INTRO, "从一个猜数字游戏开始",
                                "想象我们在 1 到 100 之间猜数字……", null, List.of()),
                        new LessonBlockDTO("blk_kp_01", BlockType.KNOWLEDGE, "循环边界",
                                "闭区间 `left <= right` 每次减半。", null, List.of()),
                        new LessonBlockDTO("blk_summary_01", BlockType.SUMMARY, "本课小结",
                                "回顾猜数字与二分查找的对应关系。", null, List.of())
                )
        );

        VersionCommitResultDTO v1 = service.commitAndRenderHtml("proj-b6", initial, "初稿");
        VersionCommitResultDTO v2 = service.applyPatch(v1.versionId(), new LessonPatchRequest(
                v1.versionId(), "blk_intro_01", PatchMode.AI_PATCH, "改为图书馆按书号找书案例"
        ));

        // 历史版本 v1 严格不可变
        LessonSnapshotDTO snap1 = service.getVersion(v1.versionId());
        assertThat(snap1.blocks().get(0).title()).isEqualTo("从一个猜数字游戏开始");
        assertThat(snap1.blocks().get(0).markdownContent()).contains("猜数字");

        // 新版本 v2：目标块标题与新案例同步，且包含跨块一致性复核提示；其他块完全未被擅自覆盖
        LessonSnapshotDTO snap2 = service.getVersion(v2.versionId());
        assertThat(snap2.versionNo()).isEqualTo(2);
        assertThat(snap2.blocks().get(0).title()).isEqualTo("从图书馆按书号找书开始");
        assertThat(snap2.blocks().get(0).markdownContent()).contains("图书编号");
        assertThat(snap2.blocks().get(1)).isEqualTo(snap1.blocks().get(1));
        assertThat(snap2.blocks().get(2)).isEqualTo(snap1.blocks().get(2));
        assertThat(v2.commitNote()).contains("已同步块标题").contains("复核提示：").contains("blk_summary_01");
    }

    private static final class InMemoryConsistencyLessonService extends LessonService {
        private final Map<String, CopyOnWriteArrayList<LessonSnapshotDTO>> byProject = new ConcurrentHashMap<>();
        private final Map<String, LessonSnapshotDTO> byId = new ConcurrentHashMap<>();
        private final Map<String, ExportArtifact> exports = new ConcurrentHashMap<>();

        InMemoryConsistencyLessonService() {
            super(mock(TaskEventPublisher.class), new LessonQualityGateValidator(), new LessonHtmlRenderer());
        }

        @Override protected List<LessonSnapshotDTO> versions(String projectId) {
            return byProject.computeIfAbsent(projectId, k -> new CopyOnWriteArrayList<>());
        }

        @Override protected LessonSnapshotDTO findVersion(String versionId) {
            return byId.get(versionId);
        }

        @Override protected void store(LessonSnapshotDTO snapshot) {
            byId.put(snapshot.versionId(), snapshot);
            byProject.computeIfAbsent(snapshot.projectId(), k -> new CopyOnWriteArrayList<>()).add(snapshot);
        }

        @Override protected void saveExport(String id, ExportArtifact artifact) {
            exports.put(id, artifact);
        }

        @Override protected ExportArtifact findExport(String id) {
            return exports.get(id);
        }

        @Override protected String rewrite(LessonSnapshotDTO base, LessonBlockDTO block, String instruction) {
            return block.markdownContent();
        }

        @Override protected RewriteResult rewriteBlock(LessonSnapshotDTO base, LessonBlockDTO block, String instruction) {
            return new RewriteResult(
                    "在图书馆按图书编号有序排列的书架上查找目标书号，每次翻开中间位置即可排除一半。",
                    "从图书馆按书号找书开始",
                    "请复核 blk_summary_01 中仍提到的“猜数字”表述是否需要同步调整"
            );
        }
    }
}
