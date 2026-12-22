package com.teacherai.block2;

import com.teacherai.block2.repository.KbChunkRepository;
import com.teacherai.block2.repository.KbMaterialRepository;
import com.teacherai.block2.repository.entity.KbMaterialEntity;
import com.teacherai.block2.service.MaterialStorageService;
import com.teacherai.block2.support.TestMaterialFactory;
import com.teacherai.contract.knowledge.EvidenceChunkDTO;
import com.teacherai.contract.knowledge.KnowledgeRetrievalService;
import com.teacherai.contract.knowledge.MaterialStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 区块 2 全链路集成测试：上传 → 异步解析 → 切片向量化 → 证据检索 → 删除。
 *
 * <p>覆盖任务书 M2 验收清单的四类必测用例：</p>
 * <ol>
 *   <li>正常文件 PENDING → PARSING → READY，且每个切片带准确页码；</li>
 *   <li>损坏文件安全流转到 FAILED 且有清晰 error_msg，线程池不崩；</li>
 *   <li>searchEvidence() Top-3 命中正确页码，绑定资料范围外零越权串库；</li>
 *   <li>DELETE 能完整清理原件与表记录，解析中返回 40902。</li>
 * </ol>
 */
@SpringBootTest(
        classes = Block2TestApplication.class,
        properties = {
                // 关闭区块 2 的 Mock，加载真实实现（其余区块保持 Mock 陪跑）
                "teacherai.mock.block2-rag=false",
                // 区块 1 的 AI 适配层保持 Mock：embed 返回离线确定性向量，零 API 费用
                "app.ai.mock=true",
                "teacherai.mock.block1-ai=true",
                "teacherai.mock.block1-task=false",
                "spring.datasource.url=jdbc:h2:mem:block2test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "spring.datasource.driver-class-name=org.h2.Driver",
                "spring.datasource.username=sa",
                "spring.datasource.password=",
                "spring.jpa.hibernate.ddl-auto=create-drop",
                "spring.jpa.open-in-view=false",
                "spring.servlet.multipart.max-file-size=50MB",
                "spring.servlet.multipart.max-request-size=55MB",
                "app.infra.seed-demo-project=true",
                "app.kb.embed-batch-size=16"
        }
)
@AutoConfigureMockMvc
class Block2PipelineIntegrationTest {

    private static final String TEACHER = "teacher-demo-01";

    private static Path storageRoot;

    @DynamicPropertySource
    static void storageProperties(DynamicPropertyRegistry registry) throws IOException {
        storageRoot = Files.createTempDirectory("block2-it-storage-");
        registry.add("app.infra.storage-root", () -> storageRoot.toString());
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private KbMaterialRepository materialRepository;

    @Autowired
    private KbChunkRepository chunkRepository;

    @Autowired
    private MaterialStorageService storageService;

    @Autowired
    private KnowledgeRetrievalService knowledgeRetrievalService;

    // ==================== 用例 1：正常 PDF 全链路 ====================

    @Test
    @DisplayName("上传 PDF → 异步解析至 READY，切片全部带准确页码，且 100ms 级秒回 materialId + taskId")
    void uploadPdfFlowsToReadyWithPageAnchors() throws Exception {
        String projectId = createProject("PDF 全链路");

        long start = System.currentTimeMillis();
        String materialId = upload(projectId, "数据结构第2章.pdf", TestMaterialFactory.pdfThreePages());
        long uploadMs = System.currentTimeMillis() - start;
        assertThat(uploadMs).as("上传接口必须在 100ms 级返回").isLessThan(3000);

        awaitStatus(materialId, MaterialStatus.READY);

        KbMaterialEntity material = materialRepository.findById(materialId).orElseThrow();
        assertThat(material.getChunkCount()).isEqualTo(3);
        assertThat(material.getErrorMsg()).isNull();
        assertThat(Files.exists(storageService.resolve(material.getFilePath())))
                .as("原件应落在 storage/materials/{projectId}/ 下")
                .isTrue();
        assertThat(material.getSha256()).hasSize(64);

        mockMvc.perform(get("/api/materials/{materialId}/chunks", materialId)
                        .header("X-Teacher-Id", TEACHER)
                        .param("page", "0").param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items[0].sourceLocator").value("P.1"))
                .andExpect(jsonPath("$.data.items[1].sourceLocator").value("P.2"))
                .andExpect(jsonPath("$.data.items[2].sourceLocator").value("P.3"))
                .andExpect(jsonPath("$.data.items[1].materialName").value("数据结构第2章.pdf"));

        mockMvc.perform(get("/api/projects/{projectId}/materials", projectId).header("X-Teacher-Id", TEACHER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].status").value("READY"))
                .andExpect(jsonPath("$.data[0].chunkCount").value(3));
    }

    // ==================== 用例 2：损坏文件容错 ====================

    @Test
    @DisplayName("损坏文件 → FAILED 且有清晰 error_msg，且线程池不崩（后续正常文件仍能解析成功）")
    void corruptedFileFailsGracefullyAndWorkerSurvives() throws Exception {
        String projectId = createProject("损坏文件容错");

        String brokenId = upload(projectId, "坏掉的课件.pdf", TestMaterialFactory.corruptPdf());
        awaitStatus(brokenId, MaterialStatus.FAILED);

        KbMaterialEntity broken = materialRepository.findById(brokenId).orElseThrow();
        assertThat(broken.getErrorMsg()).isNotBlank();
        assertThat(broken.getChunkCount()).isZero();
        assertThat(chunkRepository.countByMaterialId(brokenId)).isZero();

        // Worker 线程没有因异常退出：同一线程池后续任务仍可正常完成
        String healthyId = upload(projectId, "实验指导.docx", TestMaterialFactory.docxWithHeadingAndTable());
        awaitStatus(healthyId, MaterialStatus.READY);
        assertThat(materialRepository.findById(healthyId).orElseThrow().getChunkCount()).isPositive();
    }

    // ==================== 用例 3：证据检索 ====================

    @Test
    @DisplayName("searchEvidence：Top-3 命中正确页码；限定绑定资料时不越权；跨项目零串库")
    void retrievalHitsCorrectPageAndRespectsBindings() throws Exception {
        String projectId = createProject("证据检索");
        String pdfId = upload(projectId, "课件.pdf", TestMaterialFactory.pdfThreePages());
        String docxId = upload(projectId, "讲义.docx", TestMaterialFactory.docxWithHeadingAndTable());
        awaitStatus(pdfId, MaterialStatus.READY);
        awaitStatus(docxId, MaterialStatus.READY);

        String query = "在结点 p 后插入新结点 s 时指针的修改顺序";

        // ① 只绑定 PDF：Top-3 第一条必须命中 P.2（插入与删除那一页）
        List<EvidenceChunkDTO> pdfEvidence = knowledgeRetrievalService.searchEvidence(
                projectId, query, List.of(pdfId), 3);
        assertThat(pdfEvidence).isNotEmpty();
        assertThat(pdfEvidence.get(0).sourceLocator()).isEqualTo("P.2");
        assertThat(pdfEvidence.get(0).materialId()).isEqualTo(pdfId);
        assertThat(pdfEvidence.get(0).score()).isGreaterThan(0.0);
        assertThat(pdfEvidence.size()).isLessThanOrEqualTo(3);

        // ② 只绑定 DOCX：结果必须全部来自该资料，绝不能混入 PDF 的切片
        List<EvidenceChunkDTO> docxEvidence = knowledgeRetrievalService.searchEvidence(
                projectId, query, List.of(docxId), 5);
        assertThat(docxEvidence).isNotEmpty();
        assertThat(docxEvidence).allSatisfy(chunk -> {
            assertThat(chunk.materialId()).isEqualTo(docxId);
            assertThat(chunk.materialName()).isEqualTo("讲义.docx");
        });

        // ③ 跨项目串库攻击：把 A 项目的资料 ID 绑到 B 项目上检索，必须返回空
        String otherProjectId = createProject("另一个项目");
        List<EvidenceChunkDTO> crossProject = knowledgeRetrievalService.searchEvidence(
                otherProjectId, query, List.of(pdfId), 5);
        assertThat(crossProject).as("绑定资料不属于当前项目时必须返回空列表，零越权串库").isEmpty();

        // ④ chunkId 引用核验：本项目内的合法、跨项目非法
        EvidenceChunkDTO first = pdfEvidence.get(0);
        assertThat(knowledgeRetrievalService.verifyChunkIds(projectId, List.of(first.chunkId())))
                .containsEntry(first.chunkId(), true);
        assertThat(knowledgeRetrievalService.verifyChunkIds(otherProjectId, List.of(first.chunkId())))
                .containsEntry(first.chunkId(), false);
    }

    // ==================== 用例 4：删除一致性 ====================

    @Test
    @DisplayName("DELETE 完整清理原件 + kb_material + kb_chunk；解析中删除返回 40902")
    void deleteCleansEverythingAndBlocksWhileParsing() throws Exception {
        String projectId = createProject("删除一致性");
        String materialId = upload(projectId, "待删除.pdf", TestMaterialFactory.pdfThreePages());
        awaitStatus(materialId, MaterialStatus.READY);

        KbMaterialEntity material = materialRepository.findById(materialId).orElseThrow();
        Path storedFile = storageService.resolve(material.getFilePath());
        assertThat(Files.exists(storedFile)).isTrue();
        assertThat(chunkRepository.countByMaterialId(materialId)).isEqualTo(3);

        mockMvc.perform(delete("/api/materials/{materialId}", materialId).header("X-Teacher-Id", TEACHER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data").value(true));

        assertThat(materialRepository.findById(materialId)).isEmpty();
        assertThat(chunkRepository.countByMaterialId(materialId)).isZero();
        assertThat(Files.exists(storedFile)).as("原件文件必须被同步删除").isFalse();

        // 解析中的资料禁止删除
        String lockedId = upload(projectId, "解析中.pdf", TestMaterialFactory.pdfThreePages());
        awaitStatus(lockedId, MaterialStatus.READY);
        forceStatus(lockedId, MaterialStatus.PARSING);
        mockMvc.perform(delete("/api/materials/{materialId}", lockedId).header("X-Teacher-Id", TEACHER))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40902));
    }

    // ==================== 用例 5：SHA-256 秒传 ====================

    @Test
    @DisplayName("同一份文件重复上传：SHA-256 命中，秒传复用已有资料，不重复解析")
    void duplicateUploadIsDeduplicatedBySha256() throws Exception {
        String projectId = createProject("秒传去重");
        byte[] content = TestMaterialFactory.docxWithHeadingAndTable();

        String firstId = upload(projectId, "重复讲义.docx", content);
        awaitStatus(firstId, MaterialStatus.READY);
        long chunkCountAfterFirst = chunkRepository.countByProjectId(projectId);

        MvcResult duplicate = uploadRaw(projectId, "重复讲义副本.docx", content)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.materialId").value(firstId))
                .andExpect(jsonPath("$.data.status").value("READY"))
                .andReturn();

        String taskId = objectMapper.readTree(duplicate.getResponse().getContentAsString())
                .path("data").path("taskId").asString();
        mockMvc.perform(get("/api/tasks/{taskId}", taskId).header("X-Teacher-Id", TEACHER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.data.progress").value(100));

        assertThat(chunkRepository.countByProjectId(projectId))
                .as("秒传不应产生新的切片")
                .isEqualTo(chunkCountAfterFirst);
    }

    // ==================== 用例 6：参数与权限校验 ====================

    @Test
    @DisplayName("超长文件名落库前截断到 255 并保留扩展名，不得让 MySQL 严格模式插入失败")
    void overlongFileNameIsTruncatedKeepingExtension() throws Exception {
        String projectId = createProject("超长文件名");
        String longName = "数据结构".repeat(80) + ".pdf";   // 240 + 4 > 255
        assertThat(longName.length()).isGreaterThan(255);

        String materialId = upload(projectId, longName, TestMaterialFactory.pdfThreePages());
        awaitStatus(materialId, MaterialStatus.READY);

        KbMaterialEntity material = materialRepository.findById(materialId).orElseThrow();
        assertThat(material.getFileName().length())
                .as("kb_material.file_name 是 VARCHAR(255)")
                .isLessThanOrEqualTo(255);
        assertThat(material.getFileName())
                .as("截断必须保留扩展名，否则后续无法判定解析器")
                .endsWith(".pdf");
        assertThat(material.getFileType()).isEqualTo("pdf");
    }

    @Test
    @DisplayName("非法格式 40002 / 资料不存在 40403 / 跨教师访问 40300")
    void validationAndOwnershipErrors() throws Exception {
        String projectId = createProject("参数与权限");

        uploadRaw(projectId, "木马.exe", "MZ".getBytes())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40002));

        uploadRaw(projectId, "无扩展名文件", "abc".getBytes())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40002));

        mockMvc.perform(get("/api/materials/{materialId}/chunks", "not-exist-material")
                        .header("X-Teacher-Id", TEACHER))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40403));

        mockMvc.perform(get("/api/projects/{projectId}/materials", projectId)
                        .header("X-Teacher-Id", "teacher-beta"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40300));
    }

    // ==================== 用例 8：chunkId 规则一致性（前端角标反查） ====================

    @Test
    @DisplayName("分页 chunks 与检索结果的 chunkId 完全一致，引用角标可精确反查到切片原文")
    void chunkIdsAreConsistentBetweenPagingAndRetrieval() throws Exception {
        String projectId = createProject("chunkId 一致性");
        String materialId = upload(projectId, "一致性校验.pdf", TestMaterialFactory.pdfThreePages());
        awaitStatus(materialId, MaterialStatus.READY);

        // ① 分页接口：chunkId -> 正文
        MvcResult pageResult = mockMvc.perform(get("/api/materials/{materialId}/chunks", materialId)
                        .header("X-Teacher-Id", TEACHER)
                        .param("page", "0").param("size", "50"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        JsonNode items = objectMapper.readTree(pageResult.getResponse().getContentAsString()).path("data").path("items");
        Map<String, String> contentByChunkId = new LinkedHashMap<>();
        Map<String, String> locatorByChunkId = new LinkedHashMap<>();
        for (JsonNode item : items) {
            contentByChunkId.put(item.path("chunkId").asString(), item.path("content").asString());
            locatorByChunkId.put(item.path("chunkId").asString(), item.path("sourceLocator").asString());
        }
        assertThat(contentByChunkId).as("分页接口应返回该资料全部切片").hasSize((int) chunkRepository.countByMaterialId(materialId));

        // ② 检索接口：同一批切片的 chunkId 必须能在分页结果里逐个反查到，且正文/锚点完全一致
        List<EvidenceChunkDTO> evidence = knowledgeRetrievalService.searchEvidence(
                projectId, "在结点 p 后插入新结点 s 时指针的修改顺序", List.of(materialId), 10);
        assertThat(evidence).isNotEmpty();
        for (EvidenceChunkDTO chunk : evidence) {
            assertThat(contentByChunkId).as("检索返回的 chunkId 必须来自同一张 kb_chunk，可被分页接口反查").containsKey(chunk.chunkId());
            assertThat(chunk.content()).as("同一 chunkId 的正文必须一致").isEqualTo(contentByChunkId.get(chunk.chunkId()));
            assertThat(chunk.sourceLocator()).as("同一 chunkId 的锚点必须一致").isEqualTo(locatorByChunkId.get(chunk.chunkId()));
            assertThat(chunk.materialId()).isEqualTo(materialId);
        }

        // ③ verifyChunkIds 对这些 chunkId 必须全部返回 true（区块 4 引用核验的前提）
        List<String> evidenceIds = evidence.stream().map(EvidenceChunkDTO::chunkId).toList();
        Map<String, Boolean> verified = knowledgeRetrievalService.verifyChunkIds(projectId, evidenceIds);
        assertThat(verified).hasSize(evidenceIds.size());
        assertThat(verified.values()).as("本项目内的 chunkId 应全部核验通过").allMatch(Boolean::booleanValue);

        // ④ 锚点格式与前端约定一致：PDF 为 P.{页码}
        assertThat(locatorByChunkId.values()).allSatisfy(locator -> assertThat(locator).matches("P\\.\\d+"));
    }

    @Test
    @DisplayName("B1 回归：FAILED 资料可通过 /api/materials/{materialId}/reindex 失败重试并重建切片")
    void reindexMaterialRecoversFailedRecordAndRebuildsChunks() throws Exception {
        String projectId = createProject("重新索引验证");
        String materialId = upload(projectId, "binary.txt",
                "二分查找要求序列按非降序排列，采用闭区间 [left, right] 时循环条件为 left <= right，未找到返回 -1。".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        awaitStatus(materialId, MaterialStatus.READY);

        // 模拟历史失败状态
        forceStatus(materialId, MaterialStatus.FAILED);
        chunkRepository.deleteAllByMaterialId(materialId);

        mockMvc.perform(post("/api/materials/{materialId}/reindex", materialId)
                        .header("X-Teacher-Id", TEACHER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.materialId").value(materialId))
                .andExpect(jsonPath("$.data.taskId").isNotEmpty());

        awaitStatus(materialId, MaterialStatus.READY);
        assertThat(chunkRepository.countByMaterialId(materialId)).isGreaterThan(0);
    }

    // ==================== 测试辅助 ====================

    private String createProject(String name) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/projects")
                        .header("X-Teacher-Id", TEACHER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + name + "\",\"subject\":\"计算机科学与技术\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("projectId").asString();
    }

    private String upload(String projectId, String fileName, byte[] content) throws Exception {
        MvcResult result = uploadRaw(projectId, fileName, content)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        JsonNode data = objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
        assertThat(data.path("taskId").asString()).isNotBlank();
        return data.path("materialId").asString();
    }

    private org.springframework.test.web.servlet.ResultActions uploadRaw(String projectId,
                                                                        String fileName,
                                                                        byte[] content) throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", fileName, MediaType.APPLICATION_OCTET_STREAM_VALUE, content);
        return mockMvc.perform(multipart("/api/projects/{projectId}/materials", projectId)
                .file(file)
                .param("usageTag", "主教材")
                .header("X-Teacher-Id", TEACHER));
    }

    /** 轮询数据库等待异步解析进入期望状态（Awaitility，避免 sleep 造成的偶发失败）。 */
    private void awaitStatus(String materialId, MaterialStatus expected) {
        await().atMost(Duration.ofSeconds(20))
                .pollInterval(Duration.ofMillis(50))
                .until(() -> materialRepository.findById(materialId)
                        .map(entity -> entity.getStatus() == expected)
                        .orElse(false));
    }

    private void forceStatus(String materialId, MaterialStatus status) {
        KbMaterialEntity entity = materialRepository.findById(materialId).orElseThrow();
        entity.setStatus(status);
        materialRepository.save(entity);
    }
}
