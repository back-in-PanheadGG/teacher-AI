package com.teacherai.block8.service;

import com.teacherai.block8.entity.LearnSessionEntity;
import com.teacherai.block8.repository.LearnSessionRepository;
import com.teacherai.contract.learning.LearningContracts.PlaybackBookmarkDTO;
import com.teacherai.contract.learning.LearningSessionQueryService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/**
 * 区块 8 只读学习会话查询服务：仅依赖 {@link LearnSessionRepository} 与 {@link ObjectMapper}，
 * 不依赖区块 6 / 7，彻底杜绝跨区块循环依赖。
 */
@Service
public class LearningSessionQueryServiceImpl implements LearningSessionQueryService {

    private final LearnSessionRepository sessions;
    private final ObjectMapper json;

    public LearningSessionQueryServiceImpl(LearnSessionRepository sessions, ObjectMapper json) {
        this.sessions = sessions;
        this.json = json;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<LearningSessionSnapshotDTO> findSessionSnapshot(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return Optional.empty();
        }
        return sessions.findById(sessionId).map(this::toSnapshot);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean existsByScriptId(String scriptId) {
        if (scriptId == null || scriptId.isBlank()) {
            return false;
        }
        return sessions.existsByScriptId(scriptId);
    }

    @Override
    @Transactional(readOnly = true)
    public Set<String> findAllReferencedScriptIds() {
        return new LinkedHashSet<>(sessions.findDistinctScriptIds());
    }

    private LearningSessionSnapshotDTO toSnapshot(LearnSessionEntity entity) {
        PlaybackBookmarkDTO current = parseBookmark(entity.getCurrentBookmarkJson());
        PlaybackBookmarkDTO anchor = parseBookmark(entity.getResumeAnchorJson());
        return new LearningSessionSnapshotDTO(
                entity.getSessionId(),
                entity.getStudentId(),
                entity.getPublicationId(),
                entity.getProjectId(),
                entity.getVersionId(),
                entity.getScriptId(),
                entity.getState(),
                entity.getStateVersion(),
                current == null ? null : current.blockId(),
                current == null ? null : current.knowledgePoint(),
                anchor == null ? null : anchor.blockId(),
                anchor == null ? null : anchor.knowledgePoint(),
                current == null ? null : current.segmentIndex(),
                anchor == null ? null : anchor.segmentIndex()
        );
    }

    private PlaybackBookmarkDTO parseBookmark(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return json.readValue(raw, PlaybackBookmarkDTO.class);
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
