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

    @Override protected String rewrite(LessonSnapshotDTO base, LessonBlockDTO block, String instruction) {
        var blocks = base.blocks();
        int index = blocks.indexOf(block);
        var neighbors = java.util.stream.IntStream.of(index - 1, index + 1)
                .filter(i -> i >= 0 && i < blocks.size())
                .mapToObj(blocks::get)
                .map(item -> item.title() + " " + java.util.Objects.toString(item.markdownContent(), ""))
                .map(summary -> summary.substring(0, Math.min(summary.length(), 300))).toList();
        var prompt = StructuredPrompt.of(base.projectId(), "LESSON_PATCH",
                "Rewrite only the supplied block according to the instruction. Preserve citations and language.",
                json.writeValueAsString(Map.of("block", block, "instruction", instruction, "neighbors", neighbors)),
                "Return a JSON object with markdownContent containing the complete revised Markdown.");
        var revised = model.generateStructured(prompt, LessonBlockDTO.class);
        String text = revised == null ? null : revised.markdownContent();
        if (text == null || text.isBlank()) throw new BusinessException(ErrorCode.MODEL_CALL_FAILED);
        return text;
    }
}
