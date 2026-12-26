package com.teacherai.block2.worker;

import com.teacherai.block2.config.ConditionalOnRealKnowledgeRag;
import com.teacherai.block2.repository.KbMaterialRepository;
import com.teacherai.block2.repository.entity.KbMaterialEntity;
import com.teacherai.block2.service.MaterialStorageService;
import com.teacherai.contract.knowledge.MaterialStatus;
import com.teacherai.contract.task.AsyncTaskDTO;
import com.teacherai.contract.task.TaskEventPublisher;
import com.teacherai.contract.task.TaskStatus;
import com.teacherai.contract.task.TaskType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 知识库在途解析任务重启恢复与终态收敛服务（单实例部署边界）：
 * <ul>
 *     <li>通过 {@link TaskEventPublisher} 契约（绝不跨区块直访 sys_async_task）发现重启前未达终态的 PARSE 任务；</li>
 *     <li>若原资料仍为 PENDING/PARSING 且原件存在，沿用原 taskId 幂等恢复解析，确保旧 taskId 必达终态；</li>
 *     <li>若原件缺失、资料已删除、已 READY/FAILED 或为无归属孤儿任务，明确标记 FAILED 终态，绝不产生永久 RUNNING 或虚假 SUCCEEDED。</li>
 * </ul>
 */
@Component
@ConditionalOnRealKnowledgeRag
public class MaterialTaskRecoveryService implements ApplicationListener<ApplicationReadyEvent> {

    private static final Logger log = LoggerFactory.getLogger(MaterialTaskRecoveryService.class);

    private final KbMaterialRepository materialRepository;
    private final MaterialStorageService storageService;
    private final MaterialParseWorker parseWorker;
    private final TaskEventPublisher taskEventPublisher;

    public MaterialTaskRecoveryService(KbMaterialRepository materialRepository,
                                       MaterialStorageService storageService,
                                       MaterialParseWorker parseWorker,
                                       TaskEventPublisher taskEventPublisher) {
        this.materialRepository = materialRepository;
        this.storageService = storageService;
        this.parseWorker = parseWorker;
        this.taskEventPublisher = taskEventPublisher;
    }

    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        recoverIncompleteTasks();
    }

    /** 幂等恢复未完成的知识库解析任务与遗留 PENDING/PARSING 资料。 */
    public synchronized RecoverySummary recoverIncompleteTasks() {
        List<AsyncTaskDTO> incompleteTasks = taskEventPublisher.findIncompleteTasks(TaskType.PARSE);
        List<KbMaterialEntity> incompleteMaterials = materialRepository
                .findByStatusInOrderByCreatedAtAsc(List.of(MaterialStatus.PENDING, MaterialStatus.PARSING));

        Map<String, List<AsyncTaskDTO>> tasksByMaterialId = new LinkedHashMap<>();
        List<AsyncTaskDTO> unlinkedTasks = new ArrayList<>();
        for (AsyncTaskDTO task : incompleteTasks) {
            String materialId = extractMaterialId(task.payload());
            if (materialId != null && !materialId.isBlank()) {
                tasksByMaterialId.computeIfAbsent(materialId, k -> new ArrayList<>()).add(task);
            } else {
                unlinkedTasks.add(task);
            }
        }

        int resumed = 0;
        int failedTerminal = 0;
        Set<String> handledMaterialIds = new HashSet<>();

        // 1. 处理已明确关联 materialId 的未完成任务
        for (Map.Entry<String, List<AsyncTaskDTO>> entry : tasksByMaterialId.entrySet()) {
            String materialId = entry.getKey();
            List<AsyncTaskDTO> tasks = entry.getValue();
            Optional<KbMaterialEntity> matOpt = materialRepository.findById(materialId);

            if (matOpt.isEmpty()) {
                for (AsyncTaskDTO t : tasks) {
                    if (failTaskQuietly(t, "服务重启清理：关联资料已不存在，解析任务终止", Map.of("materialId", materialId))) {
                        failedTerminal++;
                    }
                }
                continue;
            }

            KbMaterialEntity mat = matOpt.get();
            if (mat.getStatus() == MaterialStatus.READY) {
                // 资料已就绪，绝不重复解析；终止陈旧遗留任务而不虚标成功
                for (AsyncTaskDTO t : tasks) {
                    if (failTaskQuietly(t, "服务重启清理：资料已就绪，终止未完成的历史解析任务",
                            Map.of("materialId", materialId, "materialStatus", "READY"))) {
                        failedTerminal++;
                    }
                }
                continue;
            }
            if (mat.getStatus() == MaterialStatus.FAILED) {
                for (AsyncTaskDTO t : tasks) {
                    if (failTaskQuietly(t, "服务重启清理：关联资料解析已失败",
                            Map.of("materialId", materialId, "materialStatus", "FAILED"))) {
                        failedTerminal++;
                    }
                }
                continue;
            }

            // 资料为 PENDING / PARSING
            handledMaterialIds.add(materialId);
            Optional<String> activeTask = parseWorker.findActiveTaskId(materialId);
            if (activeTask.isPresent()) {
                // 已在本进程恢复运行，幂等跳过（仅清理多余旧任务）
                for (AsyncTaskDTO t : tasks) {
                    if (!t.taskId().equals(activeTask.get())
                            && failTaskQuietly(t, "服务重启清理：重复遗留解析任务已取消", Map.of("materialId", materialId))) {
                        failedTerminal++;
                    }
                }
                continue;
            }

            // 仅保留最新一个 taskId 恢复执行，其余重复旧任务全部显式终结为 FAILED
            AsyncTaskDTO primary = tasks.getLast();
            for (int i = 0; i < tasks.size() - 1; i++) {
                if (failTaskQuietly(tasks.get(i), "服务重启清理：重复遗留解析任务已取消",
                        Map.of("materialId", materialId, "supersededBy", primary.taskId()))) {
                    failedTerminal++;
                }
            }

            if (isRawFilePresent(mat)) {
                if (parseWorker.submitIfNotActive(materialId, primary.taskId())) {
                    resumed++;
                    log.info("重启恢复知识库解析任务: materialId={}, taskId={}", materialId, primary.taskId());
                }
            } else {
                markMaterialFailed(mat, "服务重启恢复失败：原件文件已缺失 (" + mat.getFilePath() + ")");
                if (failTaskQuietly(primary, "服务重启恢复失败：原件文件缺失，请重新上传资料",
                        Map.of("materialId", materialId))) {
                    failedTerminal++;
                }
            }
        }

        // 2. 处理无 materialId 载荷的旧版遗留未完成 PARSE 任务（兼容升级前数据库）
        // 严禁仅靠两条独立的时间排序猜测旧任务与资料的归属（反序时会把两份材料的成功/失败结果互换）；
        // 无法唯一证明归属的旧任务统一显式终止并记录迁移原因，再由步骤 3 为每份待解析资料单独补建显式绑定 materialId 的任务。
        for (AsyncTaskDTO orphanTask : unlinkedTasks) {
            Map<String, Object> migrationPayload = new LinkedHashMap<>();
            migrationPayload.put("migrationReason", "UNLINKED_LEGACY_TASK");
            migrationPayload.put("action", "TERMINATED_AND_RESCHEDULED_BY_MATERIAL");
            if (failTaskQuietly(orphanTask,
                    "服务重启迁移：旧版解析任务缺少 materialId 关联，无法唯一确认归属，已安全终止并按资料单独重新调度",
                    migrationPayload)) {
                failedTerminal++;
            }
        }

        // 3. 处理没有任何有效任务关联的 PENDING/PARSING 资料（含由旧版无关联任务迁移而来的资料）
        for (KbMaterialEntity mat : incompleteMaterials) {
            if (handledMaterialIds.contains(mat.getMaterialId())
                    || parseWorker.findActiveTaskId(mat.getMaterialId()).isPresent()) {
                continue;
            }
            if (!isRawFilePresent(mat)) {
                markMaterialFailed(mat, "服务重启恢复失败：原件文件已缺失 (" + mat.getFilePath() + ")");
                failedTerminal++;
                continue;
            }
            Map<String, Object> recoveryPayload = new LinkedHashMap<>();
            recoveryPayload.put("materialId", mat.getMaterialId());
            recoveryPayload.put("recoveredFromRestart", true);
            String recoveryTaskId = taskEventPublisher.createTask(
                    mat.getProjectId(), TaskType.PARSE,
                    "服务重启恢复解析资料《" + mat.getFileName() + "》",
                    recoveryPayload);
            if (parseWorker.submitIfNotActive(mat.getMaterialId(), recoveryTaskId)) {
                resumed++;
                log.info("重启为未关联待解析资料创建恢复任务: materialId={}, taskId={}", mat.getMaterialId(), recoveryTaskId);
            }
        }

        if (resumed > 0 || failedTerminal > 0) {
            log.info("知识库重启任务恢复完成: resumed={}, failedTerminal={}", resumed, failedTerminal);
        }
        return new RecoverySummary(resumed, failedTerminal);
    }

    private boolean isRawFilePresent(KbMaterialEntity mat) {
        if (mat.getFilePath() == null || mat.getFilePath().isBlank()) {
            return false;
        }
        try {
            Path path = storageService.resolve(mat.getFilePath());
            return Files.exists(path);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private void markMaterialFailed(KbMaterialEntity mat, String reason) {
        mat.setStatus(MaterialStatus.FAILED);
        mat.setErrorMsg(reason);
        mat.setChunkCount(0);
        mat.setUpdatedAt(Instant.now());
        materialRepository.save(mat);
    }

    private boolean failTaskQuietly(AsyncTaskDTO task, String message, Object payload) {
        try {
            taskEventPublisher.updateProgress(task.taskId(), TaskStatus.FAILED, task.progress(), message, payload);
            return true;
        } catch (RuntimeException ex) {
            log.debug("收敛遗留任务终态时跳过 taskId={}: {}", task.taskId(), ex.getMessage());
            return false;
        }
    }

    private static String extractMaterialId(Object payload) {
        if (payload instanceof Map<?, ?> map) {
            Object val = map.get("materialId");
            return val == null ? null : String.valueOf(val);
        }
        return null;
    }

    public record RecoverySummary(int resumedCount, int failedTerminalCount) {
    }
}
