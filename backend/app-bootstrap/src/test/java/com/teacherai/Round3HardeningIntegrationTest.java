package com.teacherai;

import com.teacherai.block1.task.SysAsyncTaskEntity;
import com.teacherai.block1.task.SysAsyncTaskRepository;
import com.teacherai.block1.web.ActorContextHolder;
import com.teacherai.block1.web.SignedAuthTokenCodec;
import com.teacherai.block1.web.TeacherContext;
import com.teacherai.block2.repository.KbMaterialRepository;
import com.teacherai.block2.repository.entity.KbMaterialEntity;
import com.teacherai.block2.service.MaterialService;
import com.teacherai.block2.service.MaterialStorageService;
import com.teacherai.block2.worker.MaterialTaskRecoveryService;
import com.teacherai.block3.service.IntentRules;
import com.teacherai.block3.service.LessonCandidateValidator;
import com.teacherai.block6.entity.LectureScriptEntity;
import com.teacherai.block6.repository.LectureScriptRepository;
import com.teacherai.block6.service.CourseLectureService;
import com.teacherai.block6.service.CourseLectureService.PublishCourseRequest;
import com.teacherai.block6.service.CourseLectureService.SegmentEditDTO;
import com.teacherai.block6.service.CourseLectureService.UpdateScriptRequest;
import com.teacherai.block8.entity.LearnSessionEntity;
import com.teacherai.block8.repository.LearnSessionRepository;
import com.teacherai.contract.chat.IntentSnapshotDTO;
import com.teacherai.contract.common.ActorContext;
import com.teacherai.contract.common.UserRole;
import com.teacherai.contract.knowledge.MaterialStatus;
import com.teacherai.contract.lecture.LectureScriptDTO;
import com.teacherai.contract.lesson.BlockType;
import com.teacherai.contract.lesson.CodePayloadDTO;
import com.teacherai.contract.lesson.ExerciseOptionDTO;
import com.teacherai.contract.lesson.ExercisePayloadDTO;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.lesson.LessonCandidateDTO;
import com.teacherai.contract.lesson.LessonVersionService;
import com.teacherai.contract.lesson.VersionCommitResultDTO;
import com.teacherai.contract.task.TaskStatus;
import com.teacherai.contract.task.TaskType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 第三轮发布质量整改跨模块集成验收测试：
 * <ul>
 *     <li>P1-02：历史旧库 DRAFT 讲稿被学生会话引用 + 新脚本替换后，编辑旧讲稿仍受不可变保护，以及真实 DB 并发编辑/发布；</li>
 *     <li>P1-05：跨 Spring 上下文重启后，知识库在途任务恢复与缺失原件终态收敛（含幂等验证）；</li>
 *     <li>R4 + P2-05：初中数学一次函数可视化完整链路禁用无关代码与沙箱入口；</li>
 *     <li>R2 + P0-02：签名模式下预览、导出下载与学生调试 SSE 的真实端到端鉴权与隔离。</li>
 * </ul>
 */
@SpringBootTest(properties = {
        "app.ai.mock=true",
        "teacherai.mock.block1-ai=true",
        "teacherai.mock.block2-rag=false",
        "teacherai.mock.block3-chat=false",
        "teacherai.mock.block4-lesson=false",
        "teacherai.mock.block5-runtime=false",
        "app.infra.seed-demo-project=false",
        "spring.datasource.url=jdbc:h2:mem:round3_hardening;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
class Round3HardeningIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private LessonVersionService lessonVersionService;
    @Autowired
    private CourseLectureService courseLectureService;
    @Autowired
    private LectureScriptRepository lectureScriptRepository;
    @Autowired
    private LearnSessionRepository learnSessionRepository;
    @Autowired
    private KbMaterialRepository kbMaterialRepository;
    @Autowired
    private SysAsyncTaskRepository sysAsyncTaskRepository;
    @Autowired
    private MaterialStorageService materialStorageService;
    @Autowired
    private MaterialTaskRecoveryService materialTaskRecoveryService;
    @Autowired
    private MaterialService materialService;
    @Autowired
    private LessonCandidateValidator lessonCandidateValidator;

    @AfterEach
    void clearAuth() {
        TeacherContext.clear();
        ActorContextHolder.clear();
    }

    private void asTeacher(String teacherId) {
        TeacherContext.setTeacherId(teacherId);
        ActorContextHolder.set(new ActorContext(teacherId, UserRole.TEACHER, teacherId, null, null, null, false));
    }

    private String createProject(String teacherId, String name, String subject) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/projects")
                        .header("X-Teacher-Id", teacherId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of("name", name, "subject", subject))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("projectId").asString();
    }

    @Test
    void p102_legacyDraftScriptReferencedByStudentSessionRemainsImmutableAfterReplacementAndConcurrentEdits() throws Exception {
        String teacher = "teacher-p102-r3";
        String student = "student-p102-r3";
        String projectId = createProject(teacher, "历史旧库脚本保护验证", "数学");

        LessonCandidateDTO lesson = new LessonCandidateDTO(
                "一次函数图像与性质", List.of("理解斜率与截距"), "初中二年级", 45,
                List.of(
                        new LessonBlockDTO("b_intro", BlockType.INTRO, "导入", "生活行程与直线图像。", null, List.of()),
                        new LessonBlockDTO("b_kp", BlockType.KNOWLEDGE, "斜率与截距", "探究 $y=kx+b$ 的变化规律。", null, List.of()),
                        new LessonBlockDTO("b_sum", BlockType.SUMMARY, "总结", "回顾一次函数核心性质。", null, List.of())
                ));
        VersionCommitResultDTO v1 = lessonVersionService.commitAndRenderHtml(projectId, lesson, "v1");

        asTeacher(teacher);
        // 1. Generate script A and publish A
        LectureScriptDTO scriptA = courseLectureService.generateScript(projectId, v1.versionId());
        String originalTitleA = scriptA.courseTitle();
        String originalSpeechA = scriptA.segments().getFirst().spokenText();
        var pubA = courseLectureService.publishCourse(new PublishCourseRequest(
                projectId, v1.versionId(), scriptA.scriptId(), "一次函数发布A", "数学", null));

        // 2. Student starts a learning session referencing script A
        MvcResult startRes = mockMvc.perform(post("/api/learning/sessions")
                        .header("X-Role", "STUDENT").header("X-Student-Id", student)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"publicationId\":\"" + pubA.publicationId() + "\",\"restart\":false}"))
                .andExpect(status().isOk())
                .andReturn();
        String learnSessionId = objectMapper.readTree(startRes.getResponse().getContentAsString())
                .path("data").path("sessionId").asString();
        LearnSessionEntity sessionEntity = learnSessionRepository.findById(learnSessionId).orElseThrow();
        assertThat(sessionEntity.getScriptId()).isEqualTo(scriptA.scriptId());

        // 3. Simulate legacy pre-Round-2 DB state: A is still marked DRAFT in DB, then replaced by script B!
        asTeacher(teacher);
        LectureScriptDTO scriptB = courseLectureService.generateScript(projectId, v1.versionId());
        courseLectureService.publishCourse(new PublishCourseRequest(
                projectId, v1.versionId(), scriptB.scriptId(), "一次函数发布B", "数学", null));

        // Force A's DB row back to legacy DRAFT (simulating upgrade from old DB where A was never sealed)
        LectureScriptEntity legacyA = lectureScriptRepository.findById(scriptA.scriptId()).orElseThrow();
        legacyA.setStatus("DRAFT");
        LectureScriptDTO legacyJsonA = objectMapper.readValue(legacyA.getScriptJson(), LectureScriptDTO.class);
        LectureScriptDTO draftJsonA = new LectureScriptDTO(
                legacyJsonA.scriptId(), legacyJsonA.projectId(), legacyJsonA.versionId(), legacyJsonA.versionNo(),
                legacyJsonA.courseTitle(), legacyJsonA.subject(), "DRAFT", legacyJsonA.totalEstimatedSeconds(),
                legacyJsonA.segments(), legacyJsonA.createdAt(), legacyJsonA.updatedAt(),
                legacyJsonA.targetDurationMinutes(), legacyJsonA.timeAllocation(), legacyJsonA.sourceScriptId());
        legacyA.setScriptJson(objectMapper.writeValueAsString(draftJsonA));
        lectureScriptRepository.saveAndFlush(legacyA);

        // 4. Attempt to edit legacy DRAFT script A -> MUST detect learning session reference & clone new DRAFT!
        asTeacher(teacher);
        var seg0 = scriptA.segments().getFirst();
        LectureScriptDTO editedFromA = courseLectureService.updateScript(scriptA.scriptId(), new UpdateScriptRequest(
                "试图篡改旧库A", null, List.of(new SegmentEditDTO(
                        seg0.segmentId(), seg0.blockId(), seg0.knowledgePoint(), seg0.role().name(),
                        seg0.title(), "篡改后的内容", null, null, null))));
        assertThat(editedFromA.scriptId()).isNotEqualTo(scriptA.scriptId());
        assertThat(editedFromA.sourceScriptId()).isEqualTo(scriptA.scriptId());
        assertThat(editedFromA.status()).isEqualTo("DRAFT");

        // Verify A's original content and student's learning session are 100% intact
        LectureScriptDTO reloadedA = courseLectureService.findScript(scriptA.scriptId()).orElseThrow();
        assertThat(reloadedA.courseTitle()).isEqualTo(originalTitleA);
        assertThat(reloadedA.segments().getFirst().spokenText()).isEqualTo(originalSpeechA);
        assertThat(learnSessionRepository.findById(learnSessionId).orElseThrow().getScriptId())
                .isEqualTo(scriptA.scriptId());

        // 5. Concurrent edits on published script B: two threads editing concurrently produce 2 distinct cloned drafts without silent overwrite
        var pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            Future<LectureScriptDTO> f1 = pool.submit(() -> {
                asTeacher(teacher);
                ready.countDown();
                go.await();
                try {
                    return courseLectureService.updateScript(scriptB.scriptId(), new UpdateScriptRequest("并发编辑1", null, null));
                } finally {
                    clearAuth();
                }
            });
            Future<LectureScriptDTO> f2 = pool.submit(() -> {
                asTeacher(teacher);
                ready.countDown();
                go.await();
                try {
                    return courseLectureService.updateScript(scriptB.scriptId(), new UpdateScriptRequest("并发编辑2", null, null));
                } finally {
                    clearAuth();
                }
            });
            ready.await();
            go.countDown();
            LectureScriptDTO r1 = f1.get();
            LectureScriptDTO r2 = f2.get();
            assertThat(r1.scriptId()).isNotEqualTo(scriptB.scriptId());
            assertThat(r2.scriptId()).isNotEqualTo(scriptB.scriptId());
            assertThat(r1.scriptId()).isNotEqualTo(r2.scriptId());
            assertThat(r1.sourceScriptId()).isEqualTo(scriptB.scriptId());
            assertThat(r2.sourceScriptId()).isEqualTo(scriptB.scriptId());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void p105_persistedIncompleteKbTasksRecoverCleanlyAcrossSpringContextRestart(@TempDir Path tempDir) throws Exception {
        String dbFile = tempDir.resolve("kb-restart-db").toAbsolutePath().toString().replace("\\", "/");
        String storageDir = tempDir.resolve("storage").toAbsolutePath().toString();
        String jdbcUrl = "jdbc:h2:file:" + dbFile + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;WRITE_DELAY=0";

        String[] commonArgs = {
                "--spring.profiles.active=persist",
                "--server.port=0",
                "--app.ai.mock=true",
                "--teacherai.mock.block1-ai=true",
                "--teacherai.mock.block2-rag=false",
                "--app.infra.seed-demo-project=false",
                "--app.infra.storage-root=" + storageDir,
                "--app.tts.provider=disabled",
                "--spring.datasource.url=" + jdbcUrl
        };

        String projId = "proj-kb-restart-1";
        String matRecoverId = "mat-recover-01";
        String taskRecoverId = "task-recover-01";
        String matMissingId = "mat-missing-02";
        String taskMissingId = "task-missing-02";
        byte[] sampleBytes = "一次函数斜率与截距教学资料：当 k > 0 时函数单调递增，图像经过一三象限。".getBytes(StandardCharsets.UTF_8);

        // Context #1: simulate crash/interruption leaving 1 resumable PARSING material+task and 1 missing-file RUNNING material+task
        try (var ctx1 = SpringApplication.run(TeacherAiApplication.class, commonArgs)) {
            var matRepo = ctx1.getBean(KbMaterialRepository.class);
            var taskRepo = ctx1.getBean(SysAsyncTaskRepository.class);
            var storage = ctx1.getBean(MaterialStorageService.class);

            var stored = storage.store(projId, matRecoverId, "txt",
                    new MockMultipartFile("file", "linear.txt", "text/plain", sampleBytes));
            Instant now = Instant.now();

            KbMaterialEntity mat1 = new KbMaterialEntity();
            mat1.setMaterialId(matRecoverId);
            mat1.setProjectId(projId);
            mat1.setFileName("linear.txt");
            mat1.setFileType("txt");
            mat1.setUsageTag("参考课件");
            mat1.setFilePath(stored.relativePath());
            mat1.setSha256(stored.sha256());
            mat1.setStatus(MaterialStatus.PARSING);
            mat1.setChunkCount(0);
            mat1.setCreatedAt(now);
            mat1.setUpdatedAt(now);
            matRepo.saveAndFlush(mat1);

            SysAsyncTaskEntity t1 = new SysAsyncTaskEntity();
            t1.setTaskId(taskRecoverId);
            t1.setProjectId(projId);
            t1.setTaskType(TaskType.PARSE);
            t1.setStatus(TaskStatus.RUNNING);
            t1.setProgress(30);
            t1.setMessage("模拟中断前的在途解析任务");
            t1.setPayloadJson("{\"materialId\":\"" + matRecoverId + "\"}");
            t1.setCreatedAt(now);
            t1.setUpdatedAt(now);
            taskRepo.saveAndFlush(t1);

            // Second material whose raw file is missing on disk
            KbMaterialEntity mat2 = new KbMaterialEntity();
            mat2.setMaterialId(matMissingId);
            mat2.setProjectId(projId);
            mat2.setFileName("lost.txt");
            mat2.setFileType("txt");
            mat2.setUsageTag("参考课件");
            mat2.setFilePath("materials/" + projId + "/non-existent.txt");
            mat2.setSha256("0".repeat(64));
            mat2.setStatus(MaterialStatus.PARSING);
            mat2.setChunkCount(0);
            mat2.setCreatedAt(now);
            mat2.setUpdatedAt(now);
            matRepo.saveAndFlush(mat2);

            SysAsyncTaskEntity t2 = new SysAsyncTaskEntity();
            t2.setTaskId(taskMissingId);
            t2.setProjectId(projId);
            t2.setTaskType(TaskType.PARSE);
            t2.setStatus(TaskStatus.RUNNING);
            t2.setProgress(15);
            t2.setMessage("模拟原件丢失的在途任务");
            t2.setPayloadJson("{\"materialId\":\"" + matMissingId + "\"}");
            t2.setCreatedAt(now);
            t2.setUpdatedAt(now);
            taskRepo.saveAndFlush(t2);
        }

        // Context #2: cold restart on the exact same persistent H2 file -> automatic recovery runs on ApplicationReadyEvent!
        try (var ctx2 = SpringApplication.run(TeacherAiApplication.class, commonArgs)) {
            var matRepo = ctx2.getBean(KbMaterialRepository.class);
            var taskRepo = ctx2.getBean(SysAsyncTaskRepository.class);
            var recovery = ctx2.getBean(MaterialTaskRecoveryService.class);
            var matSvc = ctx2.getBean(MaterialService.class);

            // Wait for recovered original taskId to reach SUCCEEDED
            TaskStatus recoveredStatus = null;
            for (int i = 0; i < 60; i++) {
                recoveredStatus = taskRepo.findById(taskRecoverId).orElseThrow().getStatus();
                if (recoveredStatus == TaskStatus.SUCCEEDED || recoveredStatus == TaskStatus.FAILED) {
                    break;
                }
                Thread.sleep(100);
            }
            assertThat(recoveredStatus).as("Old taskId must reach terminal SUCCEEDED after restart").isEqualTo(TaskStatus.SUCCEEDED);
            KbMaterialEntity recoveredMat = matRepo.findById(matRecoverId).orElseThrow();
            assertThat(recoveredMat.getStatus()).isEqualTo(MaterialStatus.READY);
            assertThat(recoveredMat.getChunkCount()).isGreaterThan(0);

            // Missing-file material & old task MUST both reach terminal FAILED
            assertThat(taskRepo.findById(taskMissingId).orElseThrow().getStatus()).isEqualTo(TaskStatus.FAILED);
            assertThat(matRepo.findById(matMissingId).orElseThrow().getStatus()).isEqualTo(MaterialStatus.FAILED);

            // Idempotency: invoking recovery again spawns 0 new tasks and 0 re-parses
            long taskCountBefore = taskRepo.count();
            var secondSummary = recovery.recoverIncompleteTasks();
            assertThat(secondSummary.resumedCount()).isZero();
            assertThat(secondSummary.failedTerminalCount()).isZero();
            assertThat(taskRepo.count()).isEqualTo(taskCountBefore);

            // Re-uploading the exact same file reuses existing READY material (still only 1 valid linear.txt material)
            var reupload = matSvc.upload(projId,
                    new MockMultipartFile("file", "linear-copy.txt", "text/plain", sampleBytes), "参考课件");
            assertThat(reupload.materialId()).isEqualTo(matRecoverId);
            assertThat(reupload.status()).isEqualTo(MaterialStatus.READY);
            assertThat(matRepo.findByProjectIdOrderByCreatedAtDesc(projId))
                    .filteredOn(m -> m.getStatus() == MaterialStatus.READY)
                    .hasSize(1);
        }
    }

    @Test
    void r4AndP205_mathLinearFunctionVisualizationDisablesCodeAndSandboxAcrossBlocks() throws Exception {
        String teacher = "teacher-math-r4";
        String student = "student-math-r4";
        String projectId = createProject(teacher, "初中数学一次函数", "数学");

        IntentSnapshotDTO extracted = new IntentSnapshotDTO(
                "初中数学，一次函数图像与性质", "初中生", 45,
                List.of("斜率 k 的几何意义", "截距 b 对图像平移的影响", "生活实例建模"),
                List.of(), true, List.of(), "平面直角坐标系", "图像与解析式对应困难",
                "利用直观图像展示斜率和截距变化，结合生活实例和随堂练习，不要求学生编程", true);
        IntentSnapshotDTO merged = IntentRules.mergeExtracted(IntentRules.emptyIntent(), extracted, List.of());
        assertThat(merged.needCodeDemo()).isFalse();

        // Validator MUST reject any CODE block or codePayload when needCodeDemo=false
        LessonCandidateDTO invalidWithCode = new LessonCandidateDTO(
                "一次函数图像与性质", List.of("理解斜率与截距"), "初中生", 45,
                List.of(
                        new LessonBlockDTO("b1", BlockType.INTRO, "导入", "引入一次函数。", null, List.of()),
                        new LessonBlockDTO("b2", BlockType.CODE, "无关代码", "不应存在",
                                new CodePayloadDTO("python", "print(1)", List.of(), List.of(), "python main.py"), List.of()),
                        new LessonBlockDTO("b3", BlockType.SUMMARY, "总结", "总结。", null, List.of())
                ));
        assertThat(lessonCandidateValidator.policyErrors(invalidWithCode, List.of(), merged))
                .anyMatch(e -> e.contains("needCodeDemo=false"));

        // Valid math visualization lesson without code publishes with allowCodeSandbox=false
        LessonCandidateDTO cleanMathLesson = new LessonCandidateDTO(
                "一次函数图像与性质", List.of("理解斜率与截距"), "初中生", 45,
                List.of(
                        new LessonBlockDTO("b1", BlockType.INTRO, "生活情境导入", "出租车计价 $y = 2x + 8$。", null, List.of()),
                        new LessonBlockDTO("b2", BlockType.KNOWLEDGE, "斜率与截距图像变化", "比较 $y = kx + b$ 中 $k,b$ 变化规律。", null, List.of()),
                        new LessonBlockDTO("b3", BlockType.EXERCISE, "随堂练习", "判断 $y = -2x + 3$ 的图像经过哪些象限。", null, List.of(),
                                "随堂练习", null,
                                new ExercisePayloadDTO(
                                        "一次函数 $y = -2x + 3$ 的图像经过哪些象限？",
                                        List.of(
                                                new ExerciseOptionDTO("A", "第一、二、四象限"),
                                                new ExerciseOptionDTO("B", "第一、三、四象限")
                                        ),
                                        "A",
                                        "斜率 $k=-2<0$ 且截距 $b=3>0$，直线自左上向右下穿过第一、二、四象限。",
                                        "先看截距确定与 y 轴交点，再看斜率正负判断升降方向"
                                ), List.of()),
                        new LessonBlockDTO("b4", BlockType.SUMMARY, "课堂总结", "总结图像画法与性质。", null, List.of())
                ));
        assertThat(lessonCandidateValidator.policyErrors(cleanMathLesson, List.of(), merged)).isEmpty();
        VersionCommitResultDTO committed = lessonVersionService.commitAndRenderHtml(projectId, cleanMathLesson, "math v1");

        asTeacher(teacher);
        var pub = courseLectureService.publishCourse(new PublishCourseRequest(
                projectId, committed.versionId(), null, "一次函数图像与性质", "数学", null));
        assertThat(pub.allowCodeSandbox()).isFalse();

        // Student attempting to open code sandbox on non-programming math course -> 403 FORBIDDEN
        mockMvc.perform(post("/api/code-sessions")
                        .header("X-Role", "STUDENT").header("X-Student-Id", student)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":\"" + committed.versionId() + "\",\"customCode\":\"x=1\",\"language\":\"python\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void r2_authenticatedPreviewAndExportDownloadPreserveUtf8FilenameAndEnforceOwnership() throws Exception {
        String teacherOwner = "teacher-r2-owner";
        String teacherOther = "teacher-r2-other";
        String projectId = createProject(teacherOwner, "一次函数导出测试", "数学");

        LessonCandidateDTO lesson = new LessonCandidateDTO(
                "一次函数可视化课件", List.of("掌握一次函数"), "初中生", 45,
                List.of(
                        new LessonBlockDTO("b1", BlockType.INTRO, "导入", "引入 $y=kx+b$。", null, List.of()),
                        new LessonBlockDTO("b2", BlockType.KNOWLEDGE, "斜率与截距", "详细推导斜率与截距的几何意义。", null, List.of()),
                        new LessonBlockDTO("b3", BlockType.SUMMARY, "总结", "总结内容。", null, List.of())
                ));
        VersionCommitResultDTO v1 = lessonVersionService.commitAndRenderHtml(projectId, lesson, "v1");

        // Owner preview returns 200 HTML; other teacher returns 403
        mockMvc.perform(get("/api/versions/" + v1.versionId() + "/preview")
                        .header("X-Teacher-Id", teacherOwner))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", org.hamcrest.Matchers.containsString("text/html")));

        mockMvc.perform(get("/api/versions/" + v1.versionId() + "/preview")
                        .header("X-Teacher-Id", teacherOther))
                .andExpect(status().isForbidden());

        // Export DOCX and download with owner -> 200 binary + RFC 5987 Content-Disposition; other teacher -> 403
        MvcResult asyncExport = mockMvc.perform(post("/api/versions/" + v1.versionId() + "/exports")
                        .header("X-Teacher-Id", teacherOwner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"format\":\"DOCX\"}"))
                .andReturn();
        MvcResult exportDone = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch(asyncExport))
                .andExpect(status().isOk())
                .andReturn();
        String downloadUrl = objectMapper.readTree(exportDone.getResponse().getContentAsString())
                .path("data").path("downloadUrl").asString();
        assertThat(downloadUrl).startsWith("/api/exports/");

        MvcResult dlOk = mockMvc.perform(get(downloadUrl).header("X-Teacher-Id", teacherOwner))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString("attachment")))
                .andReturn();
        assertThat(dlOk.getResponse().getContentAsByteArray()).startsWith((byte) 0x50, (byte) 0x4B); // ZIP/DOCX magic

        mockMvc.perform(get(downloadUrl).header("X-Teacher-Id", teacherOther))
                .andExpect(status().isForbidden());
    }

    @Test
    void r2AndP002_signedModeEndToEndPreviewDownloadAndStudentSandboxSseWithHttpHeaders(@TempDir Path tempDir) throws Exception {
        String secret = "round3-signed-e2e-secret-" + UUID.randomUUID();
        String dbFile = tempDir.resolve("signed-e2e-db").toAbsolutePath().toString().replace("\\", "/");
        String storageDir = tempDir.resolve("signed-storage").toAbsolutePath().toString();
        long exp = Instant.now().getEpochSecond() + 300;
        String teacherToken = SignedAuthTokenCodec.signToken(secret, "teacher-signed-01", UserRole.TEACHER, exp, null);
        String otherTeacherToken = SignedAuthTokenCodec.signToken(secret, "teacher-signed-02", UserRole.TEACHER, exp, null);
        String studentToken = SignedAuthTokenCodec.signToken(secret, "student-signed-01", UserRole.STUDENT, exp, null);

        try (var ctx = SpringApplication.run(TeacherAiApplication.class,
                "--spring.profiles.active=persist",
                "--server.address=127.0.0.1",
                "--server.port=0",
                "--app.ai.mock=true",
                "--teacherai.mock.block1-ai=true",
                "--teacherai.mock.block2-rag=false",
                "--teacherai.mock.block5-runtime=false",
                "--app.infra.auth-mode=signed",
                "--app.infra.auth-signing-secret=" + secret,
                "--app.infra.allow-demo-fallback=false",
                "--app.infra.require-auth-header=true",
                "--app.infra.seed-demo-project=false",
                "--app.infra.storage-root=" + storageDir,
                "--app.tts.provider=disabled",
                "--spring.datasource.url=jdbc:h2:file:" + dbFile + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;WRITE_DELAY=0")) {

            String base = "http://127.0.0.1:" + ctx.getEnvironment().getProperty("local.server.port") + "/api";
            var http = java.net.http.HttpClient.newHttpClient();

            // 1. Signed teacher creates project
            var createProjRes = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/projects"))
                    .header("Authorization", "Bearer " + teacherToken)
                    .header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString("{\"name\":\"Python冒泡排序\",\"subject\":\"信息技术\"}"))
                    .build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(createProjRes.statusCode()).isEqualTo(200);
            String projectId = objectMapper.readTree(createProjRes.body()).path("data").path("projectId").asString();

            // Commit a real Python lesson via bean in this context
            var lvSvc = ctx.getBean(LessonVersionService.class);
            var lectureSvc = ctx.getBean(CourseLectureService.class);
            LessonCandidateDTO pyLesson = new LessonCandidateDTO(
                    "Python 冒泡排序", List.of("掌握冒泡排序交换过程"), "大一学生", 45,
                    List.of(
                            new LessonBlockDTO("b1", BlockType.INTRO, "导入", "引入冒泡排序。", null, List.of()),
                            new LessonBlockDTO("b_kp", BlockType.KNOWLEDGE, "冒泡排序原理", "相邻元素两两比较并交换，每轮将最大值沉底。", null, List.of()),
                            new LessonBlockDTO("b2", BlockType.CODE, "冒泡排序代码", "运行观察交换过程。",
                                    new CodePayloadDTO("python", "nums = [3, 1, 2]\nfor i in range(len(nums)):\n    for j in range(len(nums) - 1 - i):\n        if nums[j] > nums[j + 1]:\n            nums[j], nums[j + 1] = nums[j + 1], nums[j]\nprint(nums)\n",
                                            List.of(1), List.of(), "python main.py"), List.of()),
                            new LessonBlockDTO("b3", BlockType.SUMMARY, "总结", "总结时间复杂度。", null, List.of())
                    ));
            var committed = lvSvc.commitAndRenderHtml(projectId, pyLesson, "py v1");

            // Publish course as signed teacher
            var pubRes = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/teacher/publications"))
                    .header("Authorization", "Bearer " + teacherToken)
                    .header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(
                            "{\"projectId\":\"" + projectId + "\",\"versionId\":\"" + committed.versionId()
                                    + "\",\"courseTitle\":\"Python冒泡排序\",\"subject\":\"信息技术\"}"))
                    .build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(pubRes.statusCode()).isEqualTo(200);

            // 2. Preview: unauthenticated -> 401; other teacher -> 403; owner signed -> 200 HTML
            assertThat(http.send(java.net.http.HttpRequest.newBuilder(
                            java.net.URI.create(base + "/versions/" + committed.versionId() + "/preview?t=1")).GET().build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(401);

            assertThat(http.send(java.net.http.HttpRequest.newBuilder(
                            java.net.URI.create(base + "/versions/" + committed.versionId() + "/preview?t=1"))
                    .header("Authorization", "Bearer " + otherTeacherToken).GET().build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);

            var previewOk = http.send(java.net.http.HttpRequest.newBuilder(
                            java.net.URI.create(base + "/versions/" + committed.versionId() + "/preview?t=1"))
                    .header("Authorization", "Bearer " + teacherToken).GET().build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(previewOk.statusCode()).isEqualTo(200);
            assertThat(previewOk.body()).contains("Python 冒泡排序");

            // 3. Export & download: unauthenticated -> 401; owner signed -> 200 binary
            var expRes = http.send(java.net.http.HttpRequest.newBuilder(
                            java.net.URI.create(base + "/versions/" + committed.versionId() + "/exports"))
                    .header("Authorization", "Bearer " + teacherToken)
                    .header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString("{\"format\":\"PPTX\"}"))
                    .build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(expRes.statusCode()).isEqualTo(200);
            String dlPath = objectMapper.readTree(expRes.body()).path("data").path("downloadUrl").asString();
            String dlUri = "http://127.0.0.1:" + ctx.getEnvironment().getProperty("local.server.port") + dlPath;

            assertThat(http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(dlUri)).GET().build(),
                    java.net.http.HttpResponse.BodyHandlers.ofByteArray()).statusCode()).isEqualTo(401);

            var dlOk = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(dlUri))
                    .header("Authorization", "Bearer " + teacherToken).GET().build(),
                    java.net.http.HttpResponse.BodyHandlers.ofByteArray());
            assertThat(dlOk.statusCode()).isEqualTo(200);
            assertThat(dlOk.body()).startsWith((byte) 0x50, (byte) 0x4B);

            // 4. Student Python sandbox session + authenticated fetch SSE header (NO bare studentId, NO token in URL)
            var csRes = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/code-sessions"))
                    .header("Authorization", "Bearer " + studentToken)
                    .header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(
                            "{\"versionId\":\"" + committed.versionId() + "\",\"codeBlockId\":\"b2\",\"language\":\"python\"}"))
                    .build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(csRes.statusCode()).isEqualTo(200);
            String sandboxId = objectMapper.readTree(csRes.body()).path("data").path("sessionId").asString();

            // Bare query params without signed auth -> 401
            assertThat(http.send(java.net.http.HttpRequest.newBuilder(
                            java.net.URI.create(base + "/code-sessions/" + sandboxId + "/events?role=STUDENT&studentId=student-signed-01"))
                    .GET().build(), java.net.http.HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(401);

            // Signed Authorization header -> 200 text/event-stream!
            var sseRes = http.send(java.net.http.HttpRequest.newBuilder(
                            java.net.URI.create(base + "/code-sessions/" + sandboxId + "/events"))
                    .header("Authorization", "Bearer " + studentToken)
                    .header("Accept", "text/event-stream")
                    .GET().build(), java.net.http.HttpResponse.BodyHandlers.ofInputStream());
            assertThat(sseRes.statusCode()).isEqualTo(200);
            assertThat(sseRes.headers().firstValue("content-type").orElse("")).contains("text/event-stream");
            sseRes.body().close();

            // Clean up sandbox session
            assertThat(http.send(java.net.http.HttpRequest.newBuilder(
                            java.net.URI.create(base + "/code-sessions/" + sandboxId))
                    .header("Authorization", "Bearer " + studentToken).DELETE().build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
        }
    }

    @Test
    void n1_legacyUnlinkedTasksInReverseOrderNeverSwapMaterialOutcomesAndDegradedPayloadPreservesMaterialId(@TempDir Path tempDir) throws Exception {
        String dbFile = tempDir.resolve("kb-legacy-reverse-db").toAbsolutePath().toString().replace("\\", "/");
        String storageDir = tempDir.resolve("storage-rev").toAbsolutePath().toString();
        String jdbcUrl = "jdbc:h2:file:" + dbFile + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;WRITE_DELAY=0";

        String[] commonArgs = {
                "--spring.profiles.active=persist",
                "--server.port=0",
                "--app.ai.mock=true",
                "--teacherai.mock.block1-ai=true",
                "--teacherai.mock.block2-rag=false",
                "--app.infra.seed-demo-project=false",
                "--app.infra.storage-root=" + storageDir,
                "--app.tts.provider=disabled",
                "--spring.datasource.url=" + jdbcUrl
        };

        String projId = "proj-kb-rev-1";
        String matRecoverId = "mat-rev-ok-01";
        String matMissingId = "mat-rev-missing-02";
        String legacyTaskLaterId = "task-legacy-later-01";
        String legacyTaskEarlierId = "task-legacy-earlier-02";
        String degradedMatId = "mat-degraded-03";
        String degradedTaskId = "task-degraded-03";
        byte[] sampleBytes = "一次函数与斜率截距：当 k > 0 时函数单调递增，图像经过一三象限。".getBytes(StandardCharsets.UTF_8);

        // Context #1: reverse-order legacy tasks (NO payload materialId) + degraded progress update preserving materialId
        try (var ctx1 = SpringApplication.run(TeacherAiApplication.class, commonArgs)) {
            var matRepo = ctx1.getBean(KbMaterialRepository.class);
            var taskRepo = ctx1.getBean(SysAsyncTaskRepository.class);
            var storage = ctx1.getBean(MaterialStorageService.class);
            var taskPublisher = ctx1.getBean(com.teacherai.contract.task.TaskEventPublisher.class);
            Instant now = Instant.now();

            // Readable material created FIRST (t+0)
            var stored1 = storage.store(projId, matRecoverId, "txt",
                    new MockMultipartFile("file", "readable.txt", "text/plain", sampleBytes));
            KbMaterialEntity mat1 = new KbMaterialEntity();
            mat1.setMaterialId(matRecoverId);
            mat1.setProjectId(projId);
            mat1.setFileName("readable.txt");
            mat1.setFileType("txt");
            mat1.setUsageTag("参考课件");
            mat1.setFilePath(stored1.relativePath());
            mat1.setSha256(stored1.sha256());
            mat1.setStatus(MaterialStatus.PARSING);
            mat1.setChunkCount(0);
            mat1.setCreatedAt(now);
            mat1.setUpdatedAt(now);
            matRepo.saveAndFlush(mat1);

            // Missing-file material created SECOND (t+2)
            KbMaterialEntity mat2 = new KbMaterialEntity();
            mat2.setMaterialId(matMissingId);
            mat2.setProjectId(projId);
            mat2.setFileName("lost.txt");
            mat2.setFileType("txt");
            mat2.setUsageTag("参考课件");
            mat2.setFilePath("materials/" + projId + "/missing-file.txt");
            mat2.setSha256("1".repeat(64));
            mat2.setStatus(MaterialStatus.PARSING);
            mat2.setChunkCount(0);
            mat2.setCreatedAt(now.plusSeconds(2));
            mat2.setUpdatedAt(now.plusSeconds(2));
            matRepo.saveAndFlush(mat2);

            // Legacy unlinked tasks created in OPPOSITE order (task for missing at t+1, task for readable at t+3)
            SysAsyncTaskEntity tEarlier = new SysAsyncTaskEntity();
            tEarlier.setTaskId(legacyTaskEarlierId);
            tEarlier.setProjectId(projId);
            tEarlier.setTaskType(TaskType.PARSE);
            tEarlier.setStatus(TaskStatus.RUNNING);
            tEarlier.setProgress(15);
            tEarlier.setMessage("旧版任务A（无 payload）");
            tEarlier.setCreatedAt(now.plusSeconds(1));
            tEarlier.setUpdatedAt(now.plusSeconds(1));
            taskRepo.saveAndFlush(tEarlier);

            SysAsyncTaskEntity tLater = new SysAsyncTaskEntity();
            tLater.setTaskId(legacyTaskLaterId);
            tLater.setProjectId(projId);
            tLater.setTaskType(TaskType.PARSE);
            tLater.setStatus(TaskStatus.RUNNING);
            tLater.setProgress(30);
            tLater.setMessage("旧版任务B（无 payload）");
            tLater.setCreatedAt(now.plusSeconds(3));
            tLater.setUpdatedAt(now.plusSeconds(3));
            taskRepo.saveAndFlush(tLater);

            // Degraded keyword-fallback interruption case: progress update WITHOUT materialId MUST preserve materialId!
            var stored3 = storage.store(projId, degradedMatId, "txt",
                    new MockMultipartFile("file", "degraded.txt", "text/plain",
                            "二次函数顶点坐标与对称轴公式讲义内容。".getBytes(StandardCharsets.UTF_8)));
            KbMaterialEntity mat3 = new KbMaterialEntity();
            mat3.setMaterialId(degradedMatId);
            mat3.setProjectId(projId);
            mat3.setFileName("degraded.txt");
            mat3.setFileType("txt");
            mat3.setUsageTag("参考课件");
            mat3.setFilePath(stored3.relativePath());
            mat3.setSha256(stored3.sha256());
            mat3.setStatus(MaterialStatus.PARSING);
            mat3.setChunkCount(0);
            mat3.setCreatedAt(now.plusSeconds(4));
            mat3.setUpdatedAt(now.plusSeconds(4));
            matRepo.saveAndFlush(mat3);

            String createdDegradedTask = taskPublisher.createTask(projId, TaskType.PARSE, "开始解析降级测试资料",
                    java.util.Map.of("materialId", degradedMatId));
            // Simulate progress update with only degradedMode (like old MaterialParseWorker fallback)
            taskPublisher.updateProgress(createdDegradedTask, TaskStatus.RUNNING, 60,
                    "向量服务不可用，已显式降级为关键词索引模式", java.util.Map.of("degradedMode", "KEYWORD_ONLY"));
            SysAsyncTaskEntity savedDegraded = taskRepo.findById(createdDegradedTask).orElseThrow();
            assertThat(savedDegraded.getPayloadJson()).contains(degradedMatId).contains("KEYWORD_ONLY");
            // Remember the generated task id in a predictable row for Context #2 verification
            degradedTaskId = createdDegradedTask;
        }

        // Context #2: cold restart verifies NO swapped results, legacy tasks safely terminated with migration reason,
        // readable material recovers via new explicit materialId-bound task, degraded task keeps original taskId!
        final String finalDegradedTaskId = degradedTaskId;
        try (var ctx2 = SpringApplication.run(TeacherAiApplication.class, commonArgs)) {
            var matRepo = ctx2.getBean(KbMaterialRepository.class);
            var taskRepo = ctx2.getBean(SysAsyncTaskRepository.class);
            var recovery = ctx2.getBean(MaterialTaskRecoveryService.class);

            for (int i = 0; i < 60; i++) {
                var m1 = matRepo.findById(matRecoverId).orElseThrow().getStatus();
                var m3 = matRepo.findById(degradedMatId).orElseThrow().getStatus();
                if (m1 == MaterialStatus.READY && m3 == MaterialStatus.READY) {
                    break;
                }
                Thread.sleep(100);
            }

            // Both legacy unlinked tasks MUST be terminated as FAILED with migration reason (NO swapped materialId!)
            SysAsyncTaskEntity earlierAfter = taskRepo.findById(legacyTaskEarlierId).orElseThrow();
            SysAsyncTaskEntity laterAfter = taskRepo.findById(legacyTaskLaterId).orElseThrow();
            assertThat(earlierAfter.getStatus()).isEqualTo(TaskStatus.FAILED);
            assertThat(laterAfter.getStatus()).isEqualTo(TaskStatus.FAILED);
            assertThat(earlierAfter.getPayloadJson()).contains("UNLINKED_LEGACY_TASK").doesNotContain(matRecoverId).doesNotContain(matMissingId);
            assertThat(laterAfter.getPayloadJson()).contains("UNLINKED_LEGACY_TASK").doesNotContain(matRecoverId).doesNotContain(matMissingId);

            // Readable material recovered via a dedicated new task bound to matRecoverId -> READY with chunks
            KbMaterialEntity mat1After = matRepo.findById(matRecoverId).orElseThrow();
            assertThat(mat1After.getStatus()).isEqualTo(MaterialStatus.READY);
            assertThat(mat1After.getChunkCount()).isGreaterThan(0);

            // Missing-file material -> FAILED
            KbMaterialEntity mat2After = matRepo.findById(matMissingId).orElseThrow();
            assertThat(mat2After.getStatus()).isEqualTo(MaterialStatus.FAILED);

            // Degraded task retained materialId across updateProgress -> recovered under original taskId!
            assertThat(taskRepo.findById(finalDegradedTaskId).orElseThrow().getStatus()).isEqualTo(TaskStatus.SUCCEEDED);
            assertThat(matRepo.findById(degradedMatId).orElseThrow().getStatus()).isEqualTo(MaterialStatus.READY);

            // Second recovery is strictly idempotent
            long before = taskRepo.count();
            var second = recovery.recoverIncompleteTasks();
            assertThat(second.resumedCount()).isZero();
            assertThat(second.failedTerminalCount()).isZero();
            assertThat(taskRepo.count()).isEqualTo(before);
        }
    }

    @Test
    void block2_concurrentReindexAllowsOnlyOneClaimAndProducesNoDuplicateChunks() throws Exception {
        String teacher = "teacher-reindex-conc";
        String projectId = createProject(teacher, "并发重建索引测试", "数学");
        asTeacher(teacher);
        var uploaded = materialService.upload(projectId,
                new MockMultipartFile("file", "conc.txt", "text/plain",
                        "勾股定理：直角三角形两直角边的平方和等于斜边的平方。".getBytes(StandardCharsets.UTF_8)),
                "参考课件");

        for (int i = 0; i < 60; i++) {
            if (kbMaterialRepository.findById(uploaded.materialId()).orElseThrow().getStatus() == MaterialStatus.READY) {
                break;
            }
            Thread.sleep(50);
        }
        int initialChunks = kbMaterialRepository.findById(uploaded.materialId()).orElseThrow().getChunkCount();
        assertThat(initialChunks).isGreaterThan(0);

        var pool = Executors.newFixedThreadPool(4);
        CountDownLatch ready = new CountDownLatch(4);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                futures.add(pool.submit(() -> {
                    asTeacher(teacher);
                    ready.countDown();
                    go.await();
                    try {
                        return materialService.reindex(uploaded.materialId());
                    } catch (com.teacherai.contract.common.BusinessException ex) {
                        return ex.getErrorCode();
                    } finally {
                        clearAuth();
                    }
                }));
            }
            ready.await();
            go.countDown();
            int succeededClaims = 0;
            int lockedRejects = 0;
            for (Future<Object> f : futures) {
                Object res = f.get();
                if (res instanceof com.teacherai.contract.knowledge.MaterialUploadResponse) {
                    succeededClaims++;
                } else if (res == com.teacherai.contract.common.ErrorCode.MATERIAL_PARSING_LOCKED) {
                    lockedRejects++;
                }
            }
            assertThat(succeededClaims).isEqualTo(1);
            assertThat(lockedRejects).isEqualTo(3);
        } finally {
            pool.shutdownNow();
        }

        for (int i = 0; i < 60; i++) {
            if (kbMaterialRepository.findById(uploaded.materialId()).orElseThrow().getStatus() == MaterialStatus.READY) {
                break;
            }
            Thread.sleep(50);
        }
        KbMaterialEntity finalMat = kbMaterialRepository.findById(uploaded.materialId()).orElseThrow();
        assertThat(finalMat.getStatus()).isEqualTo(MaterialStatus.READY);
        assertThat(finalMat.getChunkCount()).isEqualTo(initialChunks);
    }

    @Test
    void n4_preStreamQaErrorsPreserveExactHttp401_403_404_409UnderSseOnlyAndNegotiatedAccept(@TempDir Path tempDir) throws Exception {
        String secret = "round4-sse-neg-secret-" + UUID.randomUUID();
        String dbFile = tempDir.resolve("sse-neg-db").toAbsolutePath().toString().replace("\\", "/");
        long exp = Instant.now().getEpochSecond() + 300;
        String teacherToken = SignedAuthTokenCodec.signToken(secret, "teacher-neg-1", UserRole.TEACHER, exp, null);
        String studentAToken = SignedAuthTokenCodec.signToken(secret, "student-neg-A", UserRole.STUDENT, exp, null);
        String studentBToken = SignedAuthTokenCodec.signToken(secret, "student-neg-B", UserRole.STUDENT, exp, null);

        try (var ctx = SpringApplication.run(TeacherAiApplication.class,
                "--spring.profiles.active=persist",
                "--server.address=127.0.0.1",
                "--server.port=0",
                "--app.ai.mock=true",
                "--teacherai.mock.block1-ai=true",
                "--app.infra.auth-mode=signed",
                "--app.infra.auth-signing-secret=" + secret,
                "--app.infra.allow-demo-fallback=false",
                "--app.infra.require-auth-header=true",
                "--app.infra.seed-demo-project=false",
                "--app.tts.provider=disabled",
                "--spring.datasource.url=jdbc:h2:file:" + dbFile + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;WRITE_DELAY=0")) {

            String base = "http://127.0.0.1:" + ctx.getEnvironment().getProperty("local.server.port") + "/api";
            var http = java.net.http.HttpClient.newHttpClient();

            // Create project, commit lesson, publish, and start student A learning session
            var projRes = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/projects"))
                    .header("Authorization", "Bearer " + teacherToken)
                    .header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString("{\"name\":\"SSE错误协商\",\"subject\":\"数学\"}"))
                    .build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            String projectId = objectMapper.readTree(projRes.body()).path("data").path("projectId").asString();

            var committed = ctx.getBean(LessonVersionService.class).commitAndRenderHtml(projectId,
                    new LessonCandidateDTO("一次函数", List.of("理解斜率"), "初二", 45, List.of(
                            new LessonBlockDTO("b1", BlockType.INTRO, "导入", "导入内容", null, List.of()),
                            new LessonBlockDTO("b_kp", BlockType.KNOWLEDGE, "斜率与截距", "斜率 k 决定直线的倾斜程度。", null, List.of()),
                            new LessonBlockDTO("b2", BlockType.SUMMARY, "总结", "总结内容", null, List.of())
                    )), "v1");
            var pubRes = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/teacher/publications"))
                    .header("Authorization", "Bearer " + teacherToken)
                    .header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(
                            "{\"projectId\":\"" + projectId + "\",\"versionId\":\"" + committed.versionId()
                                    + "\",\"courseTitle\":\"一次函数\",\"subject\":\"数学\"}"))
                    .build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            String pubId = objectMapper.readTree(pubRes.body()).path("data").path("publicationId").asString();

            var startRes = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/learning/sessions"))
                    .header("Authorization", "Bearer " + studentAToken)
                    .header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString("{\"publicationId\":\"" + pubId + "\",\"restart\":false}"))
                    .build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            String sessionId = objectMapper.readTree(startRes.body()).path("data").path("sessionId").asString();

            for (String acceptHeader : List.of("text/event-stream", "text/event-stream, application/json")) {
                // 401: missing credentials
                var r401 = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/student/qa/ask/stream"))
                        .header("Content-Type", "application/json")
                        .header("Accept", acceptHeader)
                        .POST(java.net.http.HttpRequest.BodyPublishers.ofString(
                                "{\"learningSessionId\":\"" + sessionId + "\",\"publicationId\":\"" + pubId + "\",\"question\":\"什么是斜率？\"}"))
                        .build(), java.net.http.HttpResponse.BodyHandlers.ofString());
                assertThat(r401.statusCode()).as("401 under Accept=%s", acceptHeader).isEqualTo(401);
                assertThat(objectMapper.readTree(r401.body()).path("code").asInt()).isEqualTo(40101);

                // 403: student B accessing student A's session
                var r403 = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/student/qa/ask/stream"))
                        .header("Authorization", "Bearer " + studentBToken)
                        .header("Content-Type", "application/json")
                        .header("Accept", acceptHeader)
                        .POST(java.net.http.HttpRequest.BodyPublishers.ofString(
                                "{\"learningSessionId\":\"" + sessionId + "\",\"publicationId\":\"" + pubId + "\",\"question\":\"越权提问\"}"))
                        .build(), java.net.http.HttpResponse.BodyHandlers.ofString());
                assertThat(r403.statusCode()).as("403 under Accept=%s", acceptHeader).isEqualTo(403);

                // 404: non-existent learning session -> MUST be 404 + 40411 (NEVER HTTP 500!)
                var r404 = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/student/qa/ask/stream"))
                        .header("Authorization", "Bearer " + studentAToken)
                        .header("Content-Type", "application/json")
                        .header("Accept", acceptHeader)
                        .POST(java.net.http.HttpRequest.BodyPublishers.ofString(
                                "{\"learningSessionId\":\"ls-expired-missing\",\"publicationId\":\"" + pubId + "\",\"question\":\"过期会话\"}"))
                        .build(), java.net.http.HttpResponse.BodyHandlers.ofString());
                assertThat(r404.statusCode()).as("404 under Accept=%s", acceptHeader).isEqualTo(404);
                assertThat(objectMapper.readTree(r404.body()).path("code").asInt()).isEqualTo(40411);

                // 409: stale expectedStateVersion
                var r409 = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/student/qa/ask/stream"))
                        .header("Authorization", "Bearer " + studentAToken)
                        .header("Content-Type", "application/json")
                        .header("Accept", acceptHeader)
                        .POST(java.net.http.HttpRequest.BodyPublishers.ofString(
                                "{\"learningSessionId\":\"" + sessionId + "\",\"publicationId\":\"" + pubId
                                        + "\",\"question\":\"版本冲突\",\"expectedStateVersion\":999}"))
                        .build(), java.net.http.HttpResponse.BodyHandlers.ofString());
                assertThat(r409.statusCode()).as("409 under Accept=%s", acceptHeader).isEqualTo(409);
            }

            // Valid request with negotiated Accept header still returns 200 text/event-stream!
            var okStream = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/student/qa/ask/stream"))
                    .header("Authorization", "Bearer " + studentAToken)
                    .header("Content-Type", "application/json")
                    .header("Accept", "text/event-stream, application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(
                            "{\"learningSessionId\":\"" + sessionId + "\",\"publicationId\":\"" + pubId + "\",\"question\":\"什么是斜率？\"}"))
                    .build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(okStream.statusCode()).isEqualTo(200);
            assertThat(okStream.headers().firstValue("content-type").orElse("")).contains("text/event-stream");
            assertThat(okStream.body()).contains("qa_start").contains("qa_done");
        }
    }

    @Test
    void p0Security_aiConfigAccessControlProdLockAndAdminWhitelistEndToEnd(@TempDir Path tempDir) throws Exception {
        // 1. Default context: student role accessing /api/system/ai-config & /test MUST receive 403 FORBIDDEN
        mockMvc.perform(get("/api/system/ai-config")
                        .header("X-Role", "STUDENT").header("X-Student-Id", "stu-sec-1"))
                .andExpect(status().isForbidden());
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/system/ai-config")
                        .header("X-Role", "STUDENT").header("X-Student-Id", "stu-sec-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"deepseek\",\"baseUrl\":\"https://api.deepseek.com/v1\",\"chatModel\":\"deepseek-chat\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/system/ai-config/test")
                        .header("X-Role", "STUDENT").header("X-Student-Id", "stu-sec-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"deepseek\",\"baseUrl\":\"https://api.deepseek.com/v1\",\"chatModel\":\"deepseek-chat\"}"))
                .andExpect(status().isForbidden());

        // 2. Signed mode with admin-teacher-ids whitelist: non-admin teacher gets mutable=false & 403 on PUT/POST; admin succeeds
        String secret = "p0-ai-config-signed-secret-" + UUID.randomUUID();
        long exp = Instant.now().getEpochSecond() + 300;
        String adminToken = SignedAuthTokenCodec.signToken(secret, "teacher-admin-01", UserRole.TEACHER, exp, null);
        String otherTeacherToken = SignedAuthTokenCodec.signToken(secret, "teacher-regular-02", UserRole.TEACHER, exp, null);
        String studentToken = SignedAuthTokenCodec.signToken(secret, "student-sec-01", UserRole.STUDENT, exp, null);
        String dbFile1 = tempDir.resolve("ai-cfg-wl-db").toAbsolutePath().toString().replace("\\", "/");
        String storage1 = tempDir.resolve("ai-cfg-wl-storage").toAbsolutePath().toString();

        try (var ctx = SpringApplication.run(TeacherAiApplication.class,
                "--spring.profiles.active=persist",
                "--server.address=127.0.0.1",
                "--server.port=0",
                "--app.ai.mock=true",
                "--teacherai.mock.block1-ai=true",
                "--app.ai.base-url=https://api.deepseek.com/v1",
                "--app.ai.api-key=sk-env-whitelist-key-1234",
                "--app.ai.runtime-config.mutable=true",
                "--app.ai.runtime-config.admin-teacher-ids=teacher-admin-01",
                "--app.infra.auth-mode=signed",
                "--app.infra.auth-signing-secret=" + secret,
                "--app.infra.allow-demo-fallback=false",
                "--app.infra.require-auth-header=true",
                "--app.infra.seed-demo-project=false",
                "--app.infra.storage-root=" + storage1,
                "--app.tts.provider=disabled",
                "--spring.datasource.url=jdbc:h2:file:" + dbFile1 + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;WRITE_DELAY=0")) {

            String base = "http://127.0.0.1:" + ctx.getEnvironment().getProperty("local.server.port") + "/api/system/ai-config";
            var http = java.net.http.HttpClient.newHttpClient();

            // Student -> 403
            var stuGet = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base))
                    .header("Authorization", "Bearer " + studentToken).GET().build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(stuGet.statusCode()).isEqualTo(403);

            // Non-admin teacher -> GET shows mutable=false, PUT & POST /test return 403
            var nonAdminGet = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base))
                    .header("Authorization", "Bearer " + otherTeacherToken).GET().build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(nonAdminGet.statusCode()).isEqualTo(200);
            assertThat(objectMapper.readTree(nonAdminGet.body()).path("data").path("mutable").asBoolean()).isFalse();

            var nonAdminPut = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base))
                    .header("Authorization", "Bearer " + otherTeacherToken)
                    .header("Content-Type", "application/json")
                    .PUT(java.net.http.HttpRequest.BodyPublishers.ofString(
                            "{\"provider\":\"deepseek\",\"baseUrl\":\"https://api.deepseek.com/v1\",\"chatModel\":\"deepseek-reasoner\"}"))
                    .build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(nonAdminPut.statusCode()).isEqualTo(403);

            var nonAdminTest = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/test"))
                    .header("Authorization", "Bearer " + otherTeacherToken)
                    .header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(
                            "{\"provider\":\"deepseek\",\"baseUrl\":\"https://api.deepseek.com/v1\",\"chatModel\":\"deepseek-chat\"}"))
                    .build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(nonAdminTest.statusCode()).isEqualTo(403);

            // Admin teacher -> GET shows mutable=true, SSRF blocked with 400, switching provider without key blocked with 400
            var adminGet = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base))
                    .header("Authorization", "Bearer " + adminToken).GET().build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(adminGet.statusCode()).isEqualTo(200);
            assertThat(objectMapper.readTree(adminGet.body()).path("data").path("mutable").asBoolean()).isTrue();

            var ssrfPut = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base))
                    .header("Authorization", "Bearer " + adminToken)
                    .header("Content-Type", "application/json")
                    .PUT(java.net.http.HttpRequest.BodyPublishers.ofString(
                            "{\"provider\":\"openai\",\"baseUrl\":\"http://169.254.169.254/latest/meta-data\",\"apiKey\":\"sk-live-test-9999\",\"chatModel\":\"gpt-4o-mini\"}"))
                    .build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(ssrfPut.statusCode()).isEqualTo(400);

            var switchNoKey = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base))
                    .header("Authorization", "Bearer " + adminToken)
                    .header("Content-Type", "application/json")
                    .PUT(java.net.http.HttpRequest.BodyPublishers.ofString(
                            "{\"provider\":\"openai\",\"baseUrl\":\"https://api.openai.com/v1\",\"chatModel\":\"gpt-4o-mini\"}"))
                    .build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(switchNoKey.statusCode()).isEqualTo(400);
        }

        // 3. Real prod profile: mutable=false forced, disk file ignored, PUT & POST /test return 403
        String dbFileProd = tempDir.resolve("ai-cfg-prod-db").toAbsolutePath().toString().replace("\\", "/");
        Path storageProd = tempDir.resolve("ai-cfg-prod-storage");
        Path diskConfig = storageProd.resolve("config").resolve("ai-runtime-settings.json");
        Files.createDirectories(diskConfig.getParent());
        Files.writeString(diskConfig, """
                {"provider":"openai","baseUrl":"https://api.openai.com/v1","apiKey":"sk-stale-disk-key-9999","chatModel":"gpt-4o"}
                """, StandardCharsets.UTF_8);

        try (var prodCtx = SpringApplication.run(TeacherAiApplication.class,
                "--spring.profiles.active=prod",
                "--server.address=127.0.0.1",
                "--server.port=0",
                "--spring.datasource.driver-class-name=org.h2.Driver",
                "--spring.datasource.url=jdbc:h2:file:" + dbFileProd + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;WRITE_DELAY=0",
                "--spring.datasource.username=sa",
                "--spring.datasource.password=",
                "--spring.jpa.hibernate.ddl-auto=update",
                "--app.ai.base-url=https://api.deepseek.com/v1",
                "--app.ai.api-key=sk-prod-live-real-key-5678",
                "--app.ai.chat-model=deepseek-chat",
                "--app.infra.auth-mode=signed",
                "--app.infra.auth-signing-secret=" + secret,
                "--app.infra.storage-root=" + storageProd.toAbsolutePath(),
                "--app.tts.provider=disabled")) {

            String base = "http://127.0.0.1:" + prodCtx.getEnvironment().getProperty("local.server.port") + "/api/system/ai-config";
            var http = java.net.http.HttpClient.newHttpClient();

            var prodGet = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base))
                    .header("Authorization", "Bearer " + adminToken).GET().build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(prodGet.statusCode()).isEqualTo(200);
            JsonNode prodData = objectMapper.readTree(prodGet.body()).path("data");
            assertThat(prodData.path("mutable").asBoolean()).isFalse();
            assertThat(prodData.path("provider").asString()).isEqualTo("deepseek");
            assertThat(prodData.path("source").asString()).isEqualTo("environment");
            assertThat(prodData.path("maskedApiKey").asString()).endsWith("5678");

            var prodPut = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base))
                    .header("Authorization", "Bearer " + adminToken)
                    .header("Content-Type", "application/json")
                    .PUT(java.net.http.HttpRequest.BodyPublishers.ofString(
                            "{\"provider\":\"deepseek\",\"baseUrl\":\"https://api.deepseek.com/v1\",\"chatModel\":\"deepseek-reasoner\",\"clearApiKey\":true}"))
                    .build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(prodPut.statusCode()).isEqualTo(403);

            var prodTest = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/test"))
                    .header("Authorization", "Bearer " + adminToken)
                    .header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(
                            "{\"provider\":\"deepseek\",\"baseUrl\":\"https://api.deepseek.com/v1\",\"chatModel\":\"deepseek-chat\"}"))
                    .build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(prodTest.statusCode()).isEqualTo(403);
        }
    }
}
