package com.teacherai.block3.service;

import com.teacherai.block3.config.Block3Configuration;
import com.teacherai.block3.config.Block3Properties;
import com.teacherai.block3.entity.ChatSessionEntity;
import com.teacherai.block3.repository.ChatIntentSnapshotRepository;
import com.teacherai.block3.repository.ChatSessionRepository;
import com.teacherai.block3.state.SessionStateMachine;
import com.teacherai.contract.chat.IntentSnapshotDTO;
import com.teacherai.contract.chat.SessionStatus;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.knowledge.EvidenceChunkDTO;
import com.teacherai.contract.knowledge.KnowledgeRetrievalService;
import com.teacherai.contract.lesson.LessonCandidateDTO;
import com.teacherai.contract.lesson.LessonVersionService;
import com.teacherai.contract.lesson.ValidationResultDTO;
import com.teacherai.contract.lesson.VersionCommitResultDTO;
import com.teacherai.contract.model.ModelAdapterClient;
import com.teacherai.contract.model.StructuredPrompt;
import com.teacherai.contract.task.TaskEventPublisher;
import com.teacherai.contract.task.TaskStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 区块 3 真实四阶段异步教学编排引擎。
 *
 * <ol>
 *   <li>20%：按冻结意图检索带 chunkId/页码的证据；无命中时显式发布“无资料命中告警”；</li>
 *   <li>50%：将意图、证据和 teach 规则 Prompt 交给模型生成候选课时；</li>
 *   <li>75%：区块 4 结构校验 + 区块 3 引用白名单核验，失败时携带错误清单定向修复，最多 2 次；</li>
 *   <li>100%：提交并渲染首个不可变版本，回填快照结果版本，推送含 versionId/previewUrl 的完成事件。</li>
 * </ol>
 */
@Service
@ConditionalOnProperty(name = "teacherai.mock.block3-chat", havingValue = "false", matchIfMissing = false)
public class LessonOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(LessonOrchestrator.class);

    private final ModelAdapterClient modelAdapterClient;
    private final KnowledgeRetrievalService knowledgeRetrievalService;
    private final LessonVersionService lessonVersionService;
    private final TaskEventPublisher taskEventPublisher;
    private final PromptTemplateLoader promptTemplateLoader;
    private final LessonCandidateValidator candidateValidator;
    private final Block3Properties properties;
    private final ChatSessionRepository sessionRepository;
    private final ChatIntentSnapshotRepository snapshotRepository;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final ThreadPoolTaskExecutor executor;

    public LessonOrchestrator(ModelAdapterClient modelAdapterClient,
                              KnowledgeRetrievalService knowledgeRetrievalService,
                              LessonVersionService lessonVersionService,
                              TaskEventPublisher taskEventPublisher,
                              PromptTemplateLoader promptTemplateLoader,
                              LessonCandidateValidator candidateValidator,
                              Block3Properties properties,
                              ChatSessionRepository sessionRepository,
                              ChatIntentSnapshotRepository snapshotRepository,
                              ObjectMapper objectMapper,
                              PlatformTransactionManager transactionManager,
                              @Qualifier(Block3Configuration.ORCHESTRATION_EXECUTOR_BEAN)
                              ThreadPoolTaskExecutor executor) {
        this.modelAdapterClient = modelAdapterClient;
        this.knowledgeRetrievalService = knowledgeRetrievalService;
        this.lessonVersionService = lessonVersionService;
        this.taskEventPublisher = taskEventPublisher;
        this.promptTemplateLoader = promptTemplateLoader;
        this.candidateValidator = candidateValidator;
        this.properties = properties;
        this.sessionRepository = sessionRepository;
        this.snapshotRepository = snapshotRepository;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.executor = executor;
    }

    public void submitGeneration(GenerationJob job) {
        executor.execute(() -> execute(job));
    }

    private void execute(GenerationJob job) {
        RunState state = new RunState();
        VersionCommitResultDTO commit = null;
        boolean sessionCompleted = false;
        try {
            ensureNotInterrupted();
            // 阶段 1（20%）：检索带来源锚点的证据。
            List<EvidenceChunkDTO> evidence = retrieveEvidence(job, state);
            Map<String, Object> evidencePayload = new LinkedHashMap<>();
            evidencePayload.put("step", 1);
            evidencePayload.put("evidenceCount", evidence.size());
            evidencePayload.put("boundMaterialCount", job.snapshot().boundMaterialIds().size());
            if (!state.warnings.isEmpty()) {
                evidencePayload.put("warnings", List.copyOf(state.warnings));
            }
            state.progress = 20;
            String evidenceMessage = evidence.isEmpty()
                    ? "无资料命中告警：未检索到可用证据，已禁止模型编造引用"
                    : "已完成课件证据检索，命中 " + evidence.size() + " 条带页码证据片段";
            taskEventPublisher.updateProgress(job.taskId(), TaskStatus.RUNNING, 20, evidenceMessage, evidencePayload);

            // 阶段 2（50%）：teach 规则 + 意图 + 证据 → 候选课时。
            ensureNotInterrupted();
            LessonCandidateDTO candidate = generateCandidate(job, evidence);
            state.progress = 50;
            taskEventPublisher.updateProgress(job.taskId(), TaskStatus.RUNNING, 50,
                    "大模型已完成结构化候选课时生成，开始校验", Map.of("step", 2));

            // 阶段 3（75%）：区块 4 校验 + 引用白名单，失败时携带错误清单修复。
            ensureNotInterrupted();
            candidate = validateAndRepair(job, candidate, evidence, state);
            state.progress = 75;
            Map<String, Object> validationPayload = new LinkedHashMap<>();
            validationPayload.put("step", 3);
            validationPayload.put("validationAttempts", state.validationAttempts);
            validationPayload.put("repairAttempts", state.repairs);
            validationPayload.put("evidenceCount", evidence.size());
            String validationMessage = state.repairs == 0
                    ? "候选课时已通过结构校验与检索引用核验"
                    : "候选课时经 " + state.repairs + " 次定向修复后通过结构校验与检索引用核验";
            taskEventPublisher.updateProgress(job.taskId(), TaskStatus.RUNNING, 75,
                    validationMessage, validationPayload);

            // 阶段 4（100%）：不可变版本落库 + HTML 预览渲染。
            ensureNotInterrupted();
            String commitNote = "由会话 " + job.sessionId() + " 自动编排生成"
                    + (state.repairs > 0 ? "（校验修复 " + state.repairs + " 次）" : "");
            commit = lessonVersionService.commitAndRenderHtml(job.projectId(), candidate, commitNote);
            if (commit == null || commit.versionId() == null || commit.versionId().isBlank()) {
                throw new IllegalStateException("课时版本提交服务未返回有效 versionId");
            }
            try {
                completeSession(job, commit.versionId());
                sessionCompleted = true;
            } catch (RuntimeException completionFailure) {
                // 版本已由区块 4 提交，不能把会话退回 READY 触发重复生成；先重试收尾。
                log.error("Block3 任务 {} 版本已提交但会话收尾失败，准备重试", job.taskId(), completionFailure);
                try {
                    completeSession(job, commit.versionId());
                    sessionCompleted = true;
                } catch (RuntimeException retryFailure) {
                    log.error("Block3 任务 {} 会话收尾重试仍失败", job.taskId(), retryFailure);
                }
            }

            Map<String, Object> successPayload = basePayload(state, evidence.size());
            successPayload.put("versionId", commit.versionId());
            successPayload.put("versionNo", commit.versionNo());
            successPayload.put("previewUrl", commit.previewUrl());
            successPayload.put("sessionFinalized", sessionCompleted);
            if (!state.warnings.isEmpty()) {
                successPayload.put("warnings", List.copyOf(state.warnings));
            }
            state.progress = 100;
            if (!sessionCompleted) {
                // 不能对外上报 SUCCEEDED 却把 DB 留在 GENERATING；保留已提交版本信息，
                // 以 FAILED 终态明确告知收尾失败。下次 startGeneration 会先按快照 resultVersionId 对账。
                failTaskQuietly(job.taskId(), state, evidence.size(), successPayload,
                        "课时版本 " + commit.versionId() + " 已提交，但会话状态收尾失败，请刷新会话后重试");
                return;
            }
            String successMessage = "课时 v" + commit.versionNo() + " 已生成完毕，可前往预览区查看";
            try {
                taskEventPublisher.updateProgress(job.taskId(), TaskStatus.SUCCEEDED, 100, successMessage, successPayload);
            } catch (RuntimeException publishFailure) {
                log.error("Block3 任务 {} 版本已提交但完成通知失败", job.taskId(), publishFailure);
                failTaskQuietly(job.taskId(), state, evidence.size(), successPayload,
                        "课时版本已生成，但完成通知失败: " + readableMessage(publishFailure));
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            if (!sessionCompleted) {
                rollbackSessionQuietly(job);
            }
            failTaskQuietly(job.taskId(), state, state.evidenceCount, committedPayload(state, commit),
                    "课时编排被中断");
        } catch (Exception failure) {
            if (failure instanceof LessonValidationException) {
                log.warn("Block3 任务 {} 校验修复后仍失败: {}", job.taskId(), failure.getMessage());
            } else {
                log.error("Block3 任务 {} 编排失败: {}", job.taskId(), failure.getMessage(), failure);
            }
            if (!sessionCompleted) {
                rollbackSessionQuietly(job);
            }
            failTaskQuietly(job.taskId(), state, state.evidenceCount, committedPayload(state, commit),
                    "课时编排失败: " + readableMessage(failure));
        }
    }

    private List<EvidenceChunkDTO> retrieveEvidence(GenerationJob job, RunState state) {
        String query = buildQuery(job.snapshot());
        List<EvidenceChunkDTO> raw = knowledgeRetrievalService.searchEvidence(
                job.projectId(), query, job.snapshot().boundMaterialIds(),
                Math.max(1, properties.getEvidenceTopK())
        );

        Map<String, EvidenceChunkDTO> unique = new LinkedHashMap<>();
        if (raw != null) {
            for (EvidenceChunkDTO chunk : raw) {
                if (chunk == null || chunk.chunkId() == null || chunk.chunkId().isBlank()) {
                    continue;
                }
                unique.putIfAbsent(chunk.chunkId().trim(), chunk);
            }
        }
        List<EvidenceChunkDTO> evidence = List.copyOf(unique.values());
        state.evidenceCount = evidence.size();
        if (evidence.isEmpty()) {
            String warning = "NO_EVIDENCE_MATCHED";
            state.warnings.add(warning);
            log.warn("Block3 任务 {} 无资料命中告警：projectId={}, boundMaterialIds={}",
                    job.taskId(), job.projectId(), job.snapshot().boundMaterialIds());
        }
        return evidence;
    }

    private LessonCandidateDTO generateCandidate(GenerationJob job, List<EvidenceChunkDTO> evidence) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("intent", job.snapshot());
        input.put("evidence", evidence);
        StructuredPrompt prompt = StructuredPrompt.of(
                job.projectId(),
                "LESSON_GENERATE",
                promptTemplateLoader.load(PromptTemplateLoader.LESSON_GENERATE),
                objectMapper.writeValueAsString(input),
                promptTemplateLoader.load(PromptTemplateLoader.LESSON_SCHEMA)
        );
        LessonCandidateDTO candidate = modelAdapterClient.generateStructured(prompt, LessonCandidateDTO.class);
        if (candidate == null) {
            throw new BusinessException(ErrorCode.MODEL_CALL_FAILED, "候选课时生成结果为空");
        }
        return candidate;
    }

    private LessonCandidateDTO validateAndRepair(GenerationJob job,
                                                  LessonCandidateDTO candidate,
                                                  List<EvidenceChunkDTO> evidence,
                                                  RunState state) throws InterruptedException {
        candidate = candidateValidator.normalizeCitations(candidate);
        List<String> errors = collectValidationErrors(candidate, evidence, job.snapshot());
        state.validationAttempts = 1;
        int maxRepairs = Math.max(0, properties.getMaxRepairAttempts());

        while (!errors.isEmpty() && state.repairs < maxRepairs) {
            ensureNotInterrupted();
            state.repairs++;
            int repairAttempt = state.repairs;
            Map<String, Object> repairPayload = new LinkedHashMap<>();
            repairPayload.put("step", 3);
            repairPayload.put("repairAttempt", repairAttempt);
            repairPayload.put("maxRepairAttempts", maxRepairs);
            repairPayload.put("errors", errors);
            state.progress = 75;
            taskEventPublisher.updateProgress(job.taskId(), TaskStatus.RUNNING, 75,
                    "候选课时校验未通过，正在执行第 " + repairAttempt + "/" + maxRepairs + " 次定向修复",
                    repairPayload);

            LessonCandidateDTO repaired;
            try {
                repaired = repairCandidate(job, candidate, evidence, errors, repairAttempt, maxRepairs);
            } catch (RuntimeException repairFailure) {
                // 保留原始校验错误，再追加本次修复调用异常；下一轮修复 Prompt 仍能看到真正的
                // 结构/引用错误，最终失败信息也不会丢失原始原因。
                List<String> combinedErrors = new ArrayList<>(errors);
                combinedErrors.add("定向修复生成调用失败（第 " + repairAttempt + " 次）: "
                        + readableMessage(repairFailure));
                errors = List.copyOf(combinedErrors);
                continue;
            }
            candidate = candidateValidator.normalizeCitations(repaired);
            state.validationAttempts++;
            errors = collectValidationErrors(candidate, evidence, job.snapshot());
        }

        if (!errors.isEmpty()) {
            state.lastErrors = errors;
            throw new LessonValidationException(
                    "候选课时校验未通过：已连续校验 " + state.validationAttempts + " 次，仍存在 "
                            + errors.size() + " 项错误：" + String.join("；", errors),
                    errors
            );
        }
        return candidate;
    }

    private List<String> collectValidationErrors(LessonCandidateDTO candidate,
                                                  List<EvidenceChunkDTO> evidence,
                                                  IntentSnapshotDTO intent) {
        Set<String> errors = new LinkedHashSet<>();
        if (candidate == null) {
            errors.add("候选课时为空");
            return List.copyOf(errors);
        }
        try {
            ValidationResultDTO validation = lessonVersionService.validateCandidate(candidate);
            if (validation == null) {
                errors.add("课时校验服务返回空结果");
            } else if (!validation.valid()) {
                if (validation.errors() != null && !validation.errors().isEmpty()) {
                    validation.errors().stream()
                            .filter(error -> error != null && !error.isBlank())
                            .forEach(errors::add);
                }
                if (errors.isEmpty()) {
                    errors.add("课时校验服务判定候选课时不合法，但未给出具体错误");
                }
            }
        } catch (RuntimeException validationFailure) {
            errors.add("课时校验调用异常: " + readableMessage(validationFailure));
        }
        errors.addAll(candidateValidator.policyErrors(candidate, evidence, intent));
        return List.copyOf(errors);
    }

    private LessonCandidateDTO repairCandidate(GenerationJob job,
                                               LessonCandidateDTO failedCandidate,
                                               List<EvidenceChunkDTO> evidence,
                                               List<String> validationErrors,
                                               int repairAttempt,
                                               int maxRepairs) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("intent", job.snapshot());
        input.put("candidate", failedCandidate);
        input.put("validationErrors", validationErrors);
        input.put("evidence", evidence);
        input.put("repairAttempt", repairAttempt);
        input.put("maxRepairAttempts", maxRepairs);
        StructuredPrompt prompt = StructuredPrompt.of(
                job.projectId(),
                "LESSON_REPAIR",
                promptTemplateLoader.load(PromptTemplateLoader.LESSON_REPAIR),
                objectMapper.writeValueAsString(input),
                promptTemplateLoader.load(PromptTemplateLoader.LESSON_SCHEMA)
        );
        LessonCandidateDTO repaired = modelAdapterClient.generateStructured(prompt, LessonCandidateDTO.class);
        if (repaired == null) {
            throw new BusinessException(ErrorCode.MODEL_CALL_FAILED, "定向修复生成结果为空");
        }
        return repaired;
    }

    private void completeSession(GenerationJob job, String versionId) {
        // 先回填快照结果，再在另一个事务中对会话行加锁并推进状态。异步收尾不参与 JVM 会话锁，
        // 避免被同会话正在进行的慢 LLM 发言阻塞；行锁保证不乱序覆盖教师发言事务写入的状态。
        Boolean attached = transactionTemplate.execute(status -> {
            int changed = snapshotRepository.attachResultVersion(job.snapshotId(), versionId);
            if (changed == 1) {
                return true;
            }
            var existing = snapshotRepository.findById(job.snapshotId()).orElse(null);
            return existing != null && versionId.equals(existing.getResultVersionId());
        });
        if (!Boolean.TRUE.equals(attached)) {
            throw new IllegalStateException("意图快照不存在或已回填其他版本: " + job.snapshotId());
        }

        transactionTemplate.executeWithoutResult(status -> {
            ChatSessionEntity session = sessionRepository.findByIdForUpdate(job.sessionId())
                    .orElseThrow(() -> new BusinessException(
                            ErrorCode.SESSION_NOT_FOUND, "备课会话不存在: " + job.sessionId()
                    ));
            if (session.getStatus() == SessionStatus.COMPLETED) {
                return;
            }
            SessionStatus next = SessionStateMachine.afterGenerationSucceeded(session.getStatus());
            session.setStatus(next);
            session.setUpdatedAt(Instant.now());
            sessionRepository.save(session);
        });
    }

    private void rollbackSessionQuietly(GenerationJob job) {
        try {
            transactionTemplate.executeWithoutResult(status -> {
                ChatSessionEntity session = sessionRepository.findByIdForUpdate(job.sessionId()).orElse(null);
                if (session != null && session.getStatus() == SessionStatus.GENERATING) {
                    boolean intentComplete;
                    try {
                        intentComplete = IntentRules.withMissingFields(objectMapper.readValue(
                                session.getActiveIntentJson(), IntentSnapshotDTO.class
                        )).missingFields().isEmpty();
                    } catch (RuntimeException malformedIntent) {
                        intentComplete = false;
                    }
                    session.setStatus(SessionStateMachine.afterGenerationFailed(
                            session.getStatus(), intentComplete
                    ));
                    session.setUpdatedAt(Instant.now());
                    sessionRepository.save(session);
                }
            });
        } catch (RuntimeException rollbackFailure) {
            log.error("Block3 任务 {} 回滚会话 {} 失败", job.taskId(), job.sessionId(), rollbackFailure);
        }
    }

    private void failTaskQuietly(String taskId,
                                 RunState state,
                                 int evidenceCount,
                                 Map<String, Object> payload,
                                 String message) {
        try {
            Map<String, Object> failurePayload = new LinkedHashMap<>(payload);
            failurePayload.putAll(basePayload(state, evidenceCount));
            failurePayload.put("reason", message);
            taskEventPublisher.updateProgress(
                    taskId, TaskStatus.FAILED, Math.clamp(state.progress, 0, 100),
                    abbreviate(message, 460), failurePayload
            );
        } catch (RuntimeException publishFailure) {
            log.error("Block3 任务 {} 标记 FAILED 或推送失败", taskId, publishFailure);
        }
    }

    private Map<String, Object> basePayload(RunState state, int evidenceCount) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("validationAttempts", state.validationAttempts);
        payload.put("repairAttempts", state.repairs);
        payload.put("evidenceCount", evidenceCount);
        if (!state.warnings.isEmpty()) {
            payload.put("warnings", List.copyOf(state.warnings));
        }
        return payload;
    }

    private Map<String, Object> committedPayload(RunState state, VersionCommitResultDTO commit) {
        Map<String, Object> payload = basePayload(state, state.evidenceCount);
        if (commit != null) {
            payload.put("versionId", commit.versionId());
            payload.put("versionNo", commit.versionNo());
            payload.put("previewUrl", commit.previewUrl());
        }
        if (state.lastErrors != null && !state.lastErrors.isEmpty()) {
            payload.put("validationErrors", state.lastErrors);
        }
        return payload;
    }

    private String buildQuery(IntentSnapshotDTO intent) {
        List<String> parts = new ArrayList<>();
        addIfPresent(parts, intent.topic());
        if (intent.keyPoints() != null) {
            for (String keyPoint : intent.keyPoints()) {
                addIfPresent(parts, keyPoint);
            }
        }
        return String.join(" ", parts);
    }

    private void ensureNotInterrupted() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("课时编排执行线程已中断");
        }
    }

    private void addIfPresent(List<String> parts, String value) {
        if (value != null && !value.isBlank()) {
            parts.add(value.trim());
        }
    }

    private String readableMessage(Throwable throwable) {
        if (throwable == null) {
            return "未知错误";
        }
        if (throwable instanceof LessonValidationException validationException
                && !validationException.validationErrors().isEmpty()) {
            return validationException.getMessage();
        }
        String message = throwable.getMessage();
        return message == null || message.isBlank() ? throwable.getClass().getSimpleName() : message;
    }

    private String abbreviate(String value, int maxLength) {
        if (value == null) {
            return "未知错误";
        }
        String normalized = value.replaceAll("\\s+", " ").trim();
        return normalized.length() <= maxLength ? normalized : normalized.substring(0, maxLength) + "…";
    }

    public record GenerationJob(String sessionId,
                                String projectId,
                                String taskId,
                                String snapshotId,
                                IntentSnapshotDTO snapshot) {
    }

    private static final class RunState {
        int progress;
        int repairs;
        int validationAttempts;
        int evidenceCount;
        final List<String> warnings = new ArrayList<>();
        List<String> lastErrors = List.of();
    }

    private static final class LessonValidationException extends RuntimeException {
        private final List<String> validationErrors;

        private LessonValidationException(String message, List<String> validationErrors) {
            super(message);
            this.validationErrors = validationErrors == null ? List.of() : List.copyOf(validationErrors);
        }

        private List<String> validationErrors() {
            return validationErrors;
        }
    }
}
