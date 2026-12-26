package com.teacherai.block2.mock;

import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.IdGenerator;
import com.teacherai.contract.common.PageResult;
import com.teacherai.contract.common.ProjectOwnershipChecker;
import com.teacherai.contract.knowledge.EvidenceChunkDTO;
import com.teacherai.contract.knowledge.MaterialStatus;
import com.teacherai.contract.knowledge.MaterialSummaryDTO;
import com.teacherai.contract.knowledge.MaterialUploadResponse;
import com.teacherai.contract.task.TaskEventPublisher;
import com.teacherai.contract.task.TaskStatus;
import com.teacherai.contract.task.TaskType;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 区块 2 Mock REST 控制器：供 Swagger 聚合展示与组长前端 Tab 1 联调演示 SSE 解析进度。
 */
@RestController
@RequestMapping("/api")
@ConditionalOnProperty(name = "teacherai.mock.block2-rag", havingValue = "true", matchIfMissing = true)
public class MockMaterialController {

    private final ProjectOwnershipChecker projectOwnershipChecker;
    private final TaskEventPublisher taskEventPublisher;
    private final ConcurrentHashMap<String, CopyOnWriteArrayList<MaterialSummaryDTO>> materialsByProject = new ConcurrentHashMap<>();
    private final ExecutorService mockParseExecutor = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "kb-mock-parse");
        thread.setDaemon(true);
        return thread;
    });

    public MockMaterialController(ProjectOwnershipChecker projectOwnershipChecker,
                                  TaskEventPublisher taskEventPublisher) {
        this.projectOwnershipChecker = projectOwnershipChecker;
        this.taskEventPublisher = taskEventPublisher;
    }

    @PostMapping(value = "/projects/{projectId}/materials", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<MaterialUploadResponse> uploadMaterial(
            @PathVariable String projectId,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "usageTag", defaultValue = "参考课件") String usageTag) {
        projectOwnershipChecker.requireOwnedProject(projectId);
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ErrorCode.UNSUPPORTED_FILE, "上传资料文件不能为空");
        }
        String fileName = file.getOriginalFilename() == null ? "slide.pdf" : file.getOriginalFilename();
        String fileType = extractExt(fileName);
        String materialId = IdGenerator.prefixed("mat-", 10);
        String taskId = taskEventPublisher.createTask(projectId, TaskType.PARSE, "收到资料《" + fileName + "》，排队解析中");

        MaterialSummaryDTO initial = new MaterialSummaryDTO(
                materialId, projectId, fileName, fileType, usageTag, MaterialStatus.PENDING, 0, null, Instant.now()
        );
        ensureProjectList(projectId).add(0, initial);

        mockParseExecutor.submit(() -> simulateAsyncParse(projectId, materialId, taskId, fileName, fileType, usageTag));

        return ApiResponse.ok(new MaterialUploadResponse(materialId, taskId, MaterialStatus.PENDING));
    }

    @GetMapping("/projects/{projectId}/materials")
    public ApiResponse<List<MaterialSummaryDTO>> listMaterials(@PathVariable String projectId) {
        projectOwnershipChecker.requireOwnedProject(projectId);
        return ApiResponse.ok(List.copyOf(ensureProjectList(projectId)));
    }

    @GetMapping("/materials/{materialId}/chunks")
    public ApiResponse<PageResult<EvidenceChunkDTO>> listChunks(
            @PathVariable String materialId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        for (CopyOnWriteArrayList<MaterialSummaryDTO> list : materialsByProject.values()) {
            for (MaterialSummaryDTO item : list) {
                if (item.materialId().equals(materialId)) {
                    projectOwnershipChecker.requireOwnedProject(item.projectId());
                    List<EvidenceChunkDTO> chunks = MockKnowledgeRetrievalService.DEFAULT_CHUNKS;
                    return ApiResponse.ok(new PageResult<>(chunks, chunks.size(), page, size));
                }
            }
        }
        List<EvidenceChunkDTO> chunks = MockKnowledgeRetrievalService.DEFAULT_CHUNKS;
        return ApiResponse.ok(new PageResult<>(chunks, chunks.size(), page, size));
    }

    @DeleteMapping("/materials/{materialId}")
    public ApiResponse<Boolean> deleteMaterial(@PathVariable String materialId) {
        for (CopyOnWriteArrayList<MaterialSummaryDTO> list : materialsByProject.values()) {
            for (MaterialSummaryDTO item : list) {
                if (item.materialId().equals(materialId)) {
                    projectOwnershipChecker.requireOwnedProject(item.projectId());
                    if (item.status() == MaterialStatus.PARSING) {
                        throw new BusinessException(ErrorCode.MATERIAL_PARSING_LOCKED);
                    }
                    list.remove(item);
                    return ApiResponse.ok(true);
                }
            }
        }
        throw new BusinessException(ErrorCode.MATERIAL_NOT_FOUND, "资料不存在: " + materialId);
    }

    @PreDestroy
    void shutdownExecutor() {
        mockParseExecutor.shutdownNow();
    }

    private CopyOnWriteArrayList<MaterialSummaryDTO> ensureProjectList(String projectId) {
        return materialsByProject.computeIfAbsent(projectId, pid -> {
            CopyOnWriteArrayList<MaterialSummaryDTO> seed = new CopyOnWriteArrayList<>();
            seed.add(new MaterialSummaryDTO(
                    "mat-demo-001", pid, "数据结构第2章-线性表与单链表.pdf", "pdf", "主教材",
                    MaterialStatus.READY, 3, null, Instant.now()
            ));
            return seed;
        });
    }

    private void simulateAsyncParse(String projectId, String materialId, String taskId,
                                    String fileName, String fileType, String usageTag) {
        try {
            Thread.sleep(350);
            replaceMaterial(projectId, materialId, new MaterialSummaryDTO(
                    materialId, projectId, fileName, fileType, usageTag, MaterialStatus.PARSING, 0, null, Instant.now()
            ));
            taskEventPublisher.updateProgress(taskId, TaskStatus.RUNNING, 25,
                    "正在提取《" + fileName + "》正文与页码定位", Map.of("materialId", materialId));

            Thread.sleep(500);
            taskEventPublisher.updateProgress(taskId, TaskStatus.RUNNING, 65,
                    "正在执行滑动窗口切片与批量向量化", Map.of("materialId", materialId));

            Thread.sleep(500);
            replaceMaterial(projectId, materialId, new MaterialSummaryDTO(
                    materialId, projectId, fileName, fileType, usageTag, MaterialStatus.READY, 3, null, Instant.now()
            ));
            taskEventPublisher.updateProgress(taskId, TaskStatus.SUCCEEDED, 100,
                    "资料《" + fileName + "》解析完成，共建立 3 条带页码证据切片",
                    Map.of("materialId", materialId, "chunkCount", 3, "status", "READY"));
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    private void replaceMaterial(String projectId, String materialId, MaterialSummaryDTO updated) {
        CopyOnWriteArrayList<MaterialSummaryDTO> list = ensureProjectList(projectId);
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).materialId().equals(materialId)) {
                list.set(i, updated);
                return;
            }
        }
    }

    private String extractExt(String fileName) {
        int idx = fileName.lastIndexOf('.');
        return (idx >= 0 && idx < fileName.length() - 1) ? fileName.substring(idx + 1).toLowerCase() : "txt";
    }
}
