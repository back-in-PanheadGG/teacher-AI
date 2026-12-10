package com.teacherai.block2.controller;

import com.teacherai.block2.service.MaterialService;
import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.common.PageResult;
import com.teacherai.contract.common.ProjectOwnershipChecker;
import com.teacherai.contract.knowledge.EvidenceChunkDTO;
import com.teacherai.contract.knowledge.MaterialSummaryDTO;
import com.teacherai.contract.knowledge.MaterialUploadResponse;
import org.slf4j.MDC;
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

import java.util.List;

/**
 * 区块 2 真实 REST 控制器：{@code teacherai.mock.block2-rag=false} 时生效。
 *
 * <p>四个端点与前端 / Swagger 完全对齐（与 {@code MockMaterialController} 同路径同签名），
 * 因此组长前端在 Mock 与真实实现之间切换时<b>零改动</b>。</p>
 *
 * <p>归属校验一律放在 Controller 主线程做：异步 Worker 线程里没有 HTTP 请求上下文
 * 与教师身份，不能也不该再调 {@link ProjectOwnershipChecker#requireOwnedProject}。</p>
 */
@RestController
@RequestMapping("/api")
@ConditionalOnProperty(name = "teacherai.mock.block2-rag", havingValue = "false")
public class MaterialController {

    private static final String MDC_TRACE_ID = "traceId";

    private final MaterialService materialService;
    private final ProjectOwnershipChecker projectOwnershipChecker;

    public MaterialController(MaterialService materialService,
                              ProjectOwnershipChecker projectOwnershipChecker) {
        this.materialService = materialService;
        this.projectOwnershipChecker = projectOwnershipChecker;
    }

    /**
     * 上传资料并异步派发解析任务（100ms 级秒回 materialId + taskId）。
     */
    @PostMapping(value = "/projects/{projectId}/materials", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<MaterialUploadResponse> uploadMaterial(
            @PathVariable String projectId,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "usageTag", required = false) String usageTag) {
        projectOwnershipChecker.requireOwnedProject(projectId);
        return ApiResponse.ok(materialService.upload(projectId, file, usageTag), traceId());
    }

    /**
     * 项目下的资料列表（含解析状态与切片数，前端进度条据此刷新）。
     */
    @GetMapping("/projects/{projectId}/materials")
    public ApiResponse<List<MaterialSummaryDTO>> listMaterials(@PathVariable String projectId) {
        projectOwnershipChecker.requireOwnedProject(projectId);
        return ApiResponse.ok(materialService.listMaterials(projectId), traceId());
    }

    /**
     * 分页查看某份资料的证据切片（前端“知识库切片”画布）。
     */
    @GetMapping("/materials/{materialId}/chunks")
    public ApiResponse<PageResult<EvidenceChunkDTO>> listChunks(
            @PathVariable String materialId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(materialService.listChunks(materialId, page, size), traceId());
    }

    /**
     * 删除资料：同步清理原件文件 + kb_material + kb_chunk + 内存索引；解析中返回 40902。
     */
    @DeleteMapping("/materials/{materialId}")
    public ApiResponse<Boolean> deleteMaterial(@PathVariable String materialId) {
        return ApiResponse.ok(materialService.deleteMaterial(materialId), traceId());
    }

    /**
     * 与区块 1 保持一致：traceId 由 block1 的 TraceIdFilter 写入 SLF4J MDC，
     * 这里用 {@link MDC} 读取即可，无需（也不允许）import 其它区块的类。
     */
    private String traceId() {
        return MDC.get(MDC_TRACE_ID);
    }
}
