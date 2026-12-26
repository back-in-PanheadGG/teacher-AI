package com.teacherai.block4.service;

import com.teacherai.block4.render.LessonHtmlRenderer;
import com.teacherai.block4.validator.LessonQualityGateValidator;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.ProjectOwnershipChecker;
import com.teacherai.contract.lesson.CodeBlockDTO;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.lesson.LessonSnapshotDTO;
import java.util.Map;
import com.teacherai.contract.model.StructuredPrompt;
import com.teacherai.contract.model.ModelAdapterClient;
import com.teacherai.contract.task.TaskEventPublisher;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

@Service
@ConditionalOnProperty(name = "teacherai.mock.block4-lesson", havingValue = "false")
public class PersistentLessonService extends LessonService {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final ModelAdapterClient model;
    private final ProjectOwnershipChecker ownership;

    public PersistentLessonService(TaskEventPublisher tasks, LessonQualityGateValidator gate,
                                   LessonHtmlRenderer renderer, JdbcTemplate db, ObjectMapper json,
                                   ModelAdapterClient model, ProjectOwnershipChecker ownership) {
        super(tasks, gate, renderer);
        this.db = db;
        this.json = json;
        this.model = model;
        this.ownership = ownership;
        // Boot only initializes in-memory databases by default. File-backed H2 needs the same schema.
        db.execute((ConnectionCallback<Void>) connection -> {
            if ("H2".equals(connection.getMetaData().getDatabaseProductName())) {
                new ResourceDatabasePopulator(new ClassPathResource("04_lesson.sql")).populate(connection);
            }
            return null;
        });
    }

    private List<LessonSnapshotDTO> read(String clause, String key) {
        return db.query("select snapshot_json from lesson_version where " + clause,
                (row, index) -> json.readValue(row.getString(1), LessonSnapshotDTO.class), key);
    }

    @Override protected List<LessonSnapshotDTO> versions(String projectId) {
        return read("project_id = ? order by version_no", projectId);
    }

    @Override protected LessonSnapshotDTO latest(String projectId) {
        return read("project_id = ? order by version_no desc limit 1", projectId).stream().findFirst().orElse(null);
    }

    @Override protected LessonSnapshotDTO findVersion(String id) {
        return read("version_id = ?", id).stream().findFirst().orElse(null);
    }

    @Override public List<CodeBlockDTO> getCodeBlocks(String versionId) {
        ownership.requireOwnedProject(getVersion(versionId).projectId());
        return super.getCodeBlocks(versionId);
    }

    @Override public java.util.Optional<CodeBlockDTO> getCodeBlock(String versionId, String blockId) {
        ownership.requireOwnedProject(getVersion(versionId).projectId());
        return super.getCodeBlock(versionId, blockId);
    }

    @Override protected void store(LessonSnapshotDTO snapshot) {
        // The unique project/version pair is the compare-and-swap across JVMs.
        try {
            db.update("insert into lesson_version(version_id, project_id, version_no, snapshot_json) values (?,?,?,?)",
                    snapshot.versionId(), snapshot.projectId(), snapshot.versionNo(), json.writeValueAsString(snapshot));
        } catch (DuplicateKeyException conflict) {
            throw conflict(latest(snapshot.projectId()));
        }
    }

    @Override protected void saveExport(String id, ExportArtifact file) {
        db.update("insert into lesson_export(export_id, project_id, file_name, content_type, content_bytes) values (?,?,?,?,?)",
                id, file.projectId(), file.fileName(), file.contentType(), file.bytes());
    }

    @Override protected ExportArtifact findExport(String id) {
        return db.query("select project_id, file_name, content_type, content_bytes from lesson_export where export_id=?",
                (row, index) -> new ExportArtifact(row.getString(1), row.getString(2), row.getString(3), row.getBytes(4)),
                id).stream().findFirst().orElse(null);
    }

    record BlockRewriteOutput(String markdownContent, String suggestedTitle, String consistencyNote) {
    }

    @Override protected String rewrite(LessonSnapshotDTO base, LessonBlockDTO block, String instruction) {
        return rewriteBlock(base, block, instruction).markdownContent();
    }

    @Override protected RewriteResult rewriteBlock(LessonSnapshotDTO base, LessonBlockDTO block, String instruction) {
        var blocks = base.blocks();
        int index = blocks.indexOf(block);
        var neighbors = java.util.stream.IntStream.of(index - 1, index + 1)
                .filter(i -> i >= 0 && i < blocks.size())
                .mapToObj(blocks::get)
                .map(item -> Map.of(
                        "blockId", java.util.Objects.toString(item.blockId(), ""),
                        "blockType", String.valueOf(item.blockType()),
                        "title", java.util.Objects.toString(item.title(), ""),
                        "summary", abbreviate(item.markdownContent(), 360)
                ))
                .toList();
        var outline = blocks.stream()
                .map(item -> java.util.Objects.toString(item.blockId(), "") + " (" + item.blockType() + "): "
                        + java.util.Objects.toString(item.title(), ""))
                .toList();
        var payload = new java.util.LinkedHashMap<String, Object>();
        payload.put("lessonTitle", java.util.Objects.toString(base.title(), ""));
        payload.put("learningObjectives", base.learningObjectives() == null ? List.of() : base.learningObjectives());
        payload.put("lessonOutline", outline);
        payload.put("currentBlockTitle", java.util.Objects.toString(block.title(), ""));
        payload.put("block", block);
        payload.put("instruction", instruction);
        payload.put("neighbors", neighbors);

        String sysPrompt = """
                你是教师 AI 互动备课系统的局部修订专家。请只改写目标 block，严禁修改其他块或编造未提供的引用。
                必须遵守：
                1. 按 instruction 完整改写目标块的 markdownContent，保留原有语言风格与合法引用语义。
                2. 检查目标块原标题 currentBlockTitle 是否与改写后的新案例/正文存在不一致（例如原标题仍写旧案例名称而正文已改为新案例）：
                   - 若确实不一致，在 suggestedTitle 中给出与新正文一致的简明块标题；
                   - 若原标题依然贴合，suggestedTitle 返回 null。
                3. 检查本次局部改写是否与整课标题 lessonTitle、学习目标 learningObjectives 或相邻块/代码/练习存在潜在冲突：
                   - 若存在需要教师复核的跨块一致性点，在 consistencyNote 中用一句话提醒教师核对（不要擅自改动其他块）；
                   - 若无明显冲突，consistencyNote 返回 null。
                """;
        String schemaHint = """
                只返回一个顶层 JSON 对象：
                {
                  "markdownContent": "string，改写后的完整 Markdown 正文（必填非空）",
                  "suggestedTitle": "string | null，仅当目标块原标题与新正文不一致时返回建议的新块标题，否则 null",
                  "consistencyNote": "string | null，跨块/整课一致性复核提示，无冲突时返回 null"
                }
                """;
        var prompt = StructuredPrompt.of(base.projectId(), "LESSON_PATCH", sysPrompt,
                json.writeValueAsString(payload), schemaHint);
        BlockRewriteOutput revised = model.generateStructured(prompt, BlockRewriteOutput.class);
        String text = revised == null ? null : revised.markdownContent();
        if (text == null || text.isBlank()) {
            throw new BusinessException(ErrorCode.MODEL_CALL_FAILED, "局部改写未返回有效正文");
        }
        return new RewriteResult(text, revised.suggestedTitle(), revised.consistencyNote());
    }

    private static String abbreviate(String text, int maxLen) {
        if (text == null) {
            return "";
        }
        return text.length() <= maxLen ? text : text.substring(0, maxLen) + "...";
    }
}
