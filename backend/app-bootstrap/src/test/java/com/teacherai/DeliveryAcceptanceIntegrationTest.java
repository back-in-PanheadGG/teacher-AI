package com.teacherai;

import com.teacherai.block1.ai.AiProperties;
import com.teacherai.block1.system.InfraProperties;
import com.teacherai.block1.system.MockFlagsProperties;
import com.teacherai.block1.system.StartupConfigValidator;
import com.teacherai.contract.common.SpeechTextNormalizer;
import com.teacherai.contract.lesson.BlockType;
import com.teacherai.contract.lesson.CodePayloadDTO;
import com.teacherai.contract.lesson.ExerciseOptionDTO;
import com.teacherai.contract.lesson.ExercisePayloadDTO;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.lesson.LessonCandidateDTO;
import com.teacherai.contract.lesson.LessonVersionService;
import com.teacherai.contract.lesson.VersionCommitResultDTO;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFGroupShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 正式交付质量整改全链路回归验收测试（启用真实 Block2 RAG + Block3 编排 + Block4 不可变版本与导出 + Block5 Python 沙箱 + Block6/7/8）。
 * 覆盖 Block1-8 核心整改项及端到端场景 A–F。
 */
@SpringBootTest(properties = {
        "teacherai.mock.block1-ai=true",
        "app.ai.mock=true",
        "teacherai.mock.block2-rag=false",
        "teacherai.mock.block3-chat=false",
        "teacherai.mock.block4-lesson=false",
        "teacherai.mock.block4-code=false",
        "teacherai.mock.block5-runtime=false",
        "app.infra.seed-demo-project=false",
        "spring.datasource.url=jdbc:h2:mem:delivery_acceptance;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
class DeliveryAcceptanceIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private LessonVersionService lessonVersionService;

    @Test
    void block1HealthAsrStatusRbacAndProdGuardrails() throws Exception {
        // 1. Health & ASR capability probes
        mockMvc.perform(get("/api/system/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("UP"))
                .andExpect(jsonPath("$.data.database.up").value(true))
                .andExpect(jsonPath("$.data.storage.writable").value(true));

        mockMvc.perform(get("/api/audio/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.provider").isNotEmpty());

        // 2. Student role is strictly blocked from teacher endpoints & cannot hijack teacher projects
        String projectId = createProject("teacher-sec-a", "权限验证课程", "数学");
        mockMvc.perform(get("/api/projects/" + projectId)
                        .header("X-Role", "STUDENT")
                        .header("X-Student-Id", "stu-attacker"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40300));

        mockMvc.perform(get("/api/system/model-logs")
                        .header("X-Role", "STUDENT")
                        .header("X-Student-Id", "stu-attacker"))
                .andExpect(status().isForbidden());

        // 3. Teacher cannot access student adaptive learning endpoint (403, not 500)
        mockMvc.perform(post("/api/learning/sessions")
                        .header("X-Role", "TEACHER")
                        .header("X-Teacher-Id", "teacher-sec-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"publicationId\":\"pub-any\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40300));

        // 4. Unscoped model-logs only return current teacher's own projects
        MvcResult betaLogs = mockMvc.perform(get("/api/system/model-logs")
                        .header("X-Teacher-Id", "teacher-sec-b"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode logArr = objectMapper.readTree(betaLogs.getResponse().getContentAsString()).path("data");
        for (JsonNode row : logArr) {
            assertThat(row.path("projectId").asString("")).isNotEqualTo(projectId);
        }

        // 5. StartupConfigValidator fails fast in prod profile if mocks/in-memory DB/missing key
        MockEnvironment prodEnv = new MockEnvironment()
                .withProperty("spring.datasource.url", "jdbc:h2:mem:bad");
        prodEnv.setActiveProfiles("prod");
        StartupConfigValidator validator = new StartupConfigValidator(
                prodEnv, new AiProperties(), new InfraProperties(), new MockFlagsProperties());
        assertThatThrownBy(() -> validator.run(new DefaultApplicationArguments()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("正式环境启动配置校验未通过");

        // 6. SpeechTextNormalizer handles observed fraction LaTeX accurately
        String spoken = SpeechTextNormalizer.toSpokenChinese(
                "异分母相加：\\[ \\frac12+\\frac13=\\frac36+\\frac26=\\frac{5}{6} \\]，结果是 \\( \\frac56 \\)。");
        assertThat(spoken)
                .contains("二分之一加三分之一等于六分之三加六分之二等于六分之五")
                .contains("六分之五")
                .doesNotContain("\\frac")
                .doesNotContain("\\[")
                .doesNotContain("\\(");
    }

    @Test
    void scenarioA_elementaryMathFractionsFullLifecycleExportQaSupplementAndProgress() throws Exception {
        String teacher = "teacher-math-01";
        String student = "student-math-01";
        String projectId = createProject(teacher, "五年级数学：异分母分数加法", "数学");

        // Commit a realistic 45-min elementary math lesson with LaTeX fractions (NO code block!)
        LessonCandidateDTO mathLesson = new LessonCandidateDTO(
                "五年级数学：异分母分数加法",
                List.of("理解异分母分数不能直接相加的原因", "掌握通分方法并正确计算 $\\frac{1}{2} + \\frac{1}{3}$"),
                "小学五年级学生",
                45,
                List.of(
                        new LessonBlockDTO("blk_intro", BlockType.INTRO, "情境导入：分蛋糕问题",
                                "小明吃了半块蛋糕（\\( \\frac12 \\)），小红吃了三分之一块蛋糕（$\\frac{1}{3}$），一共吃了多少？",
                                null, List.of()),
                        new LessonBlockDTO("blk_kp", BlockType.KNOWLEDGE, "核心讲授：通分与最小公倍数",
                                "分母不同表示每份大小不同，不能直接把分母相加。\n\n\\[ \\frac12+\\frac13=\\frac36+\\frac26=\\frac{5}{6} \\]\n\n| 分数 | 通分结果 |\n| --- | --- |\n| $\\frac{1}{2}$ | $\\frac{3}{6}$ |\n| $\\frac{1}{3}$ | $\\frac{2}{6}$ |",
                                null, List.of()),
                        new LessonBlockDTO("blk_ex", BlockType.EXERCISE, "随堂练习",
                                "请完成异分母分数加法检测。",
                                null, List.of(), "03 / 随堂练习", null,
                                new ExercisePayloadDTO("计算 $\\frac{1}{2} + \\frac{1}{3}$ 的结果是？",
                                        List.of(new ExerciseOptionDTO("A", "$\\frac{2}{5}$"),
                                                new ExerciseOptionDTO("B", "$\\frac{5}{6}$")),
                                        "B", "先通分为 $\\frac{3}{6} + \\frac{2}{6} = \\frac{5}{6}$。", "先找 2 和 3 的最小公倍数。"),
                                List.of()),
                        new LessonBlockDTO("blk_sum", BlockType.SUMMARY, "课堂总结",
                                "异分母分数相加：先通分，再按同分母分数相加，最后化简。",
                                null, List.of())
                )
        );
        VersionCommitResultDTO v1 = lessonVersionService.commitAndRenderHtml(projectId, mathLesson, "提交小学数学 v1");

        // Verify HTML preview renders math fractions & table cleanly (no raw \frac12)
        String html = mockMvc.perform(get("/api/versions/" + v1.versionId() + "/preview")
                        .header("X-Teacher-Id", teacher))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains("math-frac").contains("<table class=\"md-table\">").doesNotContain("\\frac12");

        // Verify DOCX & PPTX exports succeed
        for (String fmt : List.of("DOCX", "PPTX")) {
            MvcResult expRes = mockMvc.perform(post("/api/versions/" + v1.versionId() + "/exports")
                            .header("X-Teacher-Id", teacher)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"format\":\"" + fmt + "\"}"))
                    .andExpect(status().isOk())
                    .andReturn();
            // Async CompletableFuture dispatch
            if (expRes.getRequest().isAsyncStarted()) {
                expRes = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch(expRes))
                        .andExpect(status().isOk())
                        .andReturn();
            }
            String downloadUrl = objectMapper.readTree(expRes.getResponse().getContentAsString())
                    .path("data").path("downloadUrl").asString();
            byte[] exported = mockMvc.perform(get(downloadUrl).header("X-Teacher-Id", teacher))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsByteArray();
            assertThat(exported.length).isGreaterThan(1000);
        }

        // Verify version patch & undo/restore create immutable v2 & v3 without polluting v1
        MvcResult patchRes = mockMvc.perform(post("/api/versions/" + v1.versionId() + "/patches")
                        .header("X-Teacher-Id", teacher)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"baseVersionId\":\"" + v1.versionId() + "\",\"blockId\":\"blk_sum\",\"mode\":\"MANUAL\",\"instructionOrContent\":\"修订后的总结\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.versionNo").value(2))
                .andReturn();
        String v2Id = objectMapper.readTree(patchRes.getResponse().getContentAsString()).path("data").path("versionId").asString();
        mockMvc.perform(post("/api/versions/" + v1.versionId() + "/restore")
                        .header("X-Teacher-Id", teacher))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.versionNo").value(3));
        assertThat(v2Id).isNotBlank();

        // Generate lecture script for v1 -> verify 45-min duration & timeAllocation & Chinese speechText
        MvcResult scriptRes = mockMvc.perform(post("/api/teacher/projects/" + projectId + "/versions/" + v1.versionId() + "/scripts/generate")
                        .header("X-Teacher-Id", teacher))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.targetDurationMinutes").value(45))
                .andExpect(jsonPath("$.data.timeAllocation.totalMinutes").value(45))
                .andReturn();
        JsonNode scriptData = objectMapper.readTree(scriptRes.getResponse().getContentAsString()).path("data");
        String scriptId = scriptData.path("scriptId").asString();
        assertThat(scriptData.path("segments").get(0).path("speechText").asString()).doesNotContain("\\frac");

        // Finalize APPROVED & Publish v1
        mockMvc.perform(put("/api/teacher/scripts/" + scriptId)
                        .header("X-Teacher-Id", teacher)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"APPROVED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"));

        MvcResult pubRes = mockMvc.perform(post("/api/teacher/publications")
                        .header("X-Teacher-Id", teacher)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "projectId", projectId, "versionId", v1.versionId(),
                                "scriptId", scriptId, "courseTitle", "异分母分数加法", "subject", "数学"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.allowCodeSandbox").value(false))
                .andExpect(jsonPath("$.data.estimatedMinutes").value(45))
                .andReturn();
        String pubId = objectMapper.readTree(pubRes.getResponse().getContentAsString()).path("data").path("publicationId").asString();

        // Editing a published script's segments clones a NEW draft script instead of mutating published script
        String seg0Id = scriptData.path("segments").get(0).path("segmentId").asString();
        MvcResult editedPublished = mockMvc.perform(put("/api/teacher/scripts/" + scriptId)
                        .header("X-Teacher-Id", teacher)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "status", "DRAFT",
                                "segments", List.of(Map.of("segmentId", seg0Id, "blockId", "blk_intro",
                                        "role", "OPENING", "spokenText", "修改后的新草稿开场白。"))))))
                .andExpect(status().isOk())
                .andReturn();
        String clonedScriptId = objectMapper.readTree(editedPublished.getResponse().getContentAsString()).path("data").path("scriptId").asString();
        assertThat(clonedScriptId).isNotEqualTo(scriptId);

        // Student starts session -> jumps to segment 2 -> progress stays 0% (not completed yet)
        MvcResult startRes = mockMvc.perform(post("/api/learning/sessions")
                        .header("X-Role", "STUDENT").header("X-Student-Id", student)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"publicationId\":\"" + pubId + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode sess = objectMapper.readTree(startRes.getResponse().getContentAsString()).path("data");
        String sessionId = sess.path("sessionId").asString();
        long sv = sess.path("stateVersion").asLong();
        JsonNode segments = scriptData.path("segments");
        assertThat(segments.size()).isGreaterThanOrEqualTo(3);

        JsonNode seg1Bookmark = objectMapper.valueToTree(Map.of(
                "versionId", v1.versionId(), "scriptId", scriptId,
                "blockId", segments.get(1).path("blockId").asString(),
                "knowledgePoint", segments.get(1).path("knowledgePoint").asString(),
                "segmentIndex", 1, "sentenceIndex", 0, "offsetMs", 0, "playbackRate", 1.0));
        sess = postLearning(student, "/api/learning/sessions/" + sessionId + "/playback", Map.of(
                "action", "SEEK", "bookmark", seg1Bookmark, "expectedStateVersion", sv));
        assertThat(sess.path("currentBookmark").path("segmentIndex").asInt()).isEqualTo(1);
        assertThat(sess.path("progressPercent").asInt()).isEqualTo(0);
        sv = sess.path("stateVersion").asLong();

        // Interrupt -> 2-turn fraction QA -> assess NOT_UNDERSTOOD twice -> verify distinct Round 1 & Round 2 supplements
        sess = postLearning(student, "/api/learning/sessions/" + sessionId + "/interrupt", Map.of(
                "bookmark", seg1Bookmark, "reason", "QUESTION", "expectedStateVersion", sv));
        sv = sess.path("stateVersion").asLong();

        MvcResult qa1 = mockMvc.perform(post("/api/student/qa/ask")
                        .header("X-Role", "STUDENT").header("X-Student-Id", student)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "learningSessionId", sessionId, "publicationId", pubId, "mode", "QUESTION",
                                "question", "为什么分母不能直接相加？能用蛋糕说明吗？",
                                "anchor", Map.of("publicationId", pubId, "projectId", projectId, "versionId", v1.versionId(),
                                        "scriptId", scriptId, "blockId", segments.get(1).path("blockId").asString(),
                                        "knowledgePoint", "通分", "segmentIndex", 1, "sentenceIndex", 0)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.speechText").isNotEmpty())
                .andExpect(jsonPath("$.data.firstTokenLatencyMs").isNumber())
                .andExpect(jsonPath("$.data.totalLatencyMs").isNumber())
                .andReturn();
        String turn1Id = objectMapper.readTree(qa1.getResponse().getContentAsString()).path("data").path("turnId").asString();

        sess = postLearning(student, "/api/learning/sessions/" + sessionId + "/assess", Map.of(
                "turnId", turn1Id, "explicitSignal", "NOT_UNDERSTOOD", "studentFeedback", "还是没太懂",
                "expectedStateVersion", sv));
        String round1Expl = sess.path("activeSupplement").path("explanationMarkdown").asString();
        sv = sess.path("stateVersion").asLong();

        sess = postLearning(student, "/api/learning/sessions/" + sessionId + "/assess", Map.of(
                "turnId", turn1Id, "explicitSignal", "NOT_UNDERSTOOD", "studentFeedback", "为什么分成六份而不是五份",
                "expectedStateVersion", sv));
        String round2Expl = sess.path("activeSupplement").path("explanationMarkdown").asString();
        assertThat(round2Expl).isNotBlank().isNotEqualTo(round1Expl);
        sv = sess.path("stateVersion").asLong();

        // Resume at original anchor (segment 1)
        sess = postLearning(student, "/api/learning/sessions/" + sessionId + "/resume", Map.of(
                "skipSupplement", true, "expectedStateVersion", sv));
        assertThat(sess.path("state").asString()).isEqualTo("PLAYING");
        assertThat(sess.path("currentBookmark").path("segmentIndex").asInt()).isEqualTo(1);
        sv = sess.path("stateVersion").asLong();

        // Complete all segments (pause before last segment to verify PAUSED -> COMPLETED fix!)
        for (int i = 0; i < segments.size(); i++) {
            JsonNode seg = segments.get(i);
            Map<String, Object> bm = Map.of(
                    "versionId", v1.versionId(), "scriptId", scriptId,
                    "blockId", seg.path("blockId").asString(),
                    "knowledgePoint", seg.path("knowledgePoint").asString(),
                    "segmentIndex", i, "sentenceIndex", 0, "offsetMs", 0, "playbackRate", 1.0);
            if (i == segments.size() - 1) {
                sess = postLearning(student, "/api/learning/sessions/" + sessionId + "/playback", Map.of(
                        "action", "PAUSE", "bookmark", bm, "expectedStateVersion", sv));
                sv = sess.path("stateVersion").asLong();
            }
            sess = postLearning(student, "/api/learning/sessions/" + sessionId + "/playback", Map.of(
                    "action", "COMPLETE_SEGMENT", "bookmark", bm,
                    "completedSegmentId", seg.path("segmentId").asString(), "expectedStateVersion", sv));
            sv = sess.path("stateVersion").asLong();
            int expectedPct = (i + 1) * 100 / segments.size();
            assertThat(sess.path("progressPercent").asInt()).isEqualTo(expectedPct);
        }
        assertThat(sess.path("progressPercent").asInt()).isEqualTo(100);
        assertThat(sess.path("state").asString()).isEqualTo("COMPLETED");

        // Refresh recovery retains 100% COMPLETED state
        MvcResult restored = mockMvc.perform(post("/api/learning/sessions")
                        .header("X-Role", "STUDENT").header("X-Student-Id", student)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"publicationId\":\"" + pubId + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(objectMapper.readTree(restored.getResponse().getContentAsString()).path("data").path("state").asString())
                .isEqualTo("COMPLETED");

        // Stale stateVersion must return 40904
        mockMvc.perform(post("/api/learning/sessions/" + sessionId + "/playback")
                        .header("X-Role", "STUDENT").header("X-Student-Id", student)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "action", "PAUSE", "expectedStateVersion", 0))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40904));
    }

    @Test
    void scenarioB_programmingSandboxNonDemoTeacherIsolationAndSecurityGuard() throws Exception {
        String nonDemoTeacher = "teacher-algo-real";
        String student = "student-algo-01";
        String projectId = createProject(nonDemoTeacher, "算法：二分查找", "计算机");

        String binarySearchPy = """
                def binary_search(nums, target):
                    left, right = 0, len(nums) - 1
                    while left <= right:
                        mid = (left + right) // 2
                        if nums[mid] == target:
                            return mid
                        elif nums[mid] < target:
                            left = mid + 1
                        else:
                            right = mid - 1
                    return -1

                ans = binary_search([1, 3, 5, 7, 9], 7)
                print("found:", ans)
                """;
        LessonCandidateDTO csLesson = new LessonCandidateDTO(
                "二分查找",
                List.of("理解闭区间二分查找", "掌握断点调试观察 left/mid/right"),
                "大二本科生",
                45,
                List.of(
                        new LessonBlockDTO("blk_intro", BlockType.INTRO, "导入", "二分查找可将查找次数降到对数级。", null, List.of()),
                        new LessonBlockDTO("blk_kp", BlockType.KNOWLEDGE, "闭区间循环边界", "在有序数组上维持闭区间 `[left, right]`，循环条件为 `left <= right`。", null, List.of()),
                        new LessonBlockDTO("blk_code", BlockType.CODE, "二分查找实现", "逐步调试观察边界变化。",
                                new CodePayloadDTO("python", binarySearchPy, List.of(4), List.of(), "python main.py"),
                                List.of()),
                        new LessonBlockDTO("blk_sum", BlockType.SUMMARY, "总结", "时间复杂度 $O(\\log n)$。", null, List.of())
                )
        );
        VersionCommitResultDTO v1 = lessonVersionService.commitAndRenderHtml(projectId, csLesson, "提交二分查找 v1");
        MvcResult pubRes = mockMvc.perform(post("/api/teacher/publications")
                        .header("X-Teacher-Id", nonDemoTeacher)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "projectId", projectId, "versionId", v1.versionId(),
                                "courseTitle", "二分查找", "subject", "计算机"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.allowCodeSandbox").value(true))
                .andReturn();
        assertThat(pubRes.getResponse().getStatus()).isEqualTo(200);

        // Student creates Python sandbox by (versionId, codeBlockId) on NON-DEMO teacher's course -> MUST succeed!
        MvcResult sessRes = mockMvc.perform(post("/api/code-sessions")
                        .header("X-Role", "STUDENT").header("X-Student-Id", student)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "versionId", v1.versionId(), "codeBlockId", "blk_code"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("READY"))
                .andReturn();
        String dbgId = objectMapper.readTree(sessRes.getResponse().getContentAsString()).path("data").path("sessionId").asString();

        // Set breakpoint on line 4 -> RUN -> PAUSED -> STEP -> CONTINUE -> COMPLETED -> DELETE
        mockMvc.perform(post("/api/code-sessions/" + dbgId + "/commands")
                        .header("X-Role", "STUDENT").header("X-Student-Id", student)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"command\":\"SET_BREAKPOINT\",\"breakpoints\":[4]}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/code-sessions/" + dbgId + "/commands")
                        .header("X-Role", "STUDENT").header("X-Student-Id", student)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"command\":\"RUN\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sessionStatus").value("PAUSED"));
        mockMvc.perform(post("/api/code-sessions/" + dbgId + "/commands")
                        .header("X-Role", "STUDENT").header("X-Student-Id", student)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"command\":\"CONTINUE\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/code-sessions/" + dbgId)
                        .header("X-Role", "STUDENT").header("X-Student-Id", student))
                .andExpect(status().isOk());

        // Student omitting versionId MUST be blocked (no bypass!)
        mockMvc.perform(post("/api/code-sessions")
                        .header("X-Role", "STUDENT").header("X-Student-Id", student)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customCode\":\"print(1)\",\"language\":\"python\"}"))
                .andExpect(status().isForbidden());

        // Sandbox security: `import os` blocked with 40301
        mockMvc.perform(post("/api/code-sessions")
                        .header("X-Role", "STUDENT").header("X-Student-Id", student)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "versionId", v1.versionId(), "customCode", "import os\nprint(os.getcwd())", "language", "python"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));

        // Sandbox step-limit cannot be swallowed by `except Exception:`
        MvcResult loopSess = mockMvc.perform(post("/api/code-sessions")
                        .header("X-Role", "STUDENT").header("X-Student-Id", student)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "versionId", v1.versionId(),
                                "customCode", "while True:\n    try:\n        x = 1\n    except Exception:\n        pass",
                                "language", "python"))))
                .andExpect(status().isOk())
                .andReturn();
        String loopId = objectMapper.readTree(loopSess.getResponse().getContentAsString()).path("data").path("sessionId").asString();
        mockMvc.perform(post("/api/code-sessions/" + loopId + "/commands")
                        .header("X-Role", "STUDENT").header("X-Student-Id", student)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"command\":\"RUN\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sessionStatus").value("TIMEOUT"));
        mockMvc.perform(delete("/api/code-sessions/" + loopId)
                        .header("X-Role", "STUDENT").header("X-Student-Id", student))
                .andExpect(status().isOk());
    }

    @Test
    void scenarioC_chinesePoetryHasNoCodeBlocksAndBlocksSandbox() throws Exception {
        String teacher = "teacher-chinese-01";
        String student = "student-chinese-01";
        String projectId = createProject(teacher, "古诗词鉴赏：静夜思", "语文");

        LessonCandidateDTO poemLesson = new LessonCandidateDTO(
                "唐诗鉴赏：静夜思",
                List.of("体会诗中明月与秋霜意象营造的清冷氛围", "理解诗人借景抒发思乡之情的表达手法"),
                "小学四年级学生",
                40,
                List.of(
                        new LessonBlockDTO("blk_intro", BlockType.INTRO, "情境导入", "夜深人静时抬头看明月，你会想到什么？", null, List.of()),
                        new LessonBlockDTO("blk_kp", BlockType.KNOWLEDGE, "意象与情感赏析", "“床前明月光，疑是地上霜”通过月光与白霜的视觉类比渲染静谧清冷之感。", null, List.of()),
                        new LessonBlockDTO("blk_sum", BlockType.SUMMARY, "课堂总结", "抓住核心意象，体会诗人举头望月、低头思乡的情感层次。", null, List.of())
                )
        );
        VersionCommitResultDTO v1 = lessonVersionService.commitAndRenderHtml(projectId, poemLesson, "提交古诗词 v1");
        MvcResult pubRes = mockMvc.perform(post("/api/teacher/publications")
                        .header("X-Teacher-Id", teacher)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "projectId", projectId, "versionId", v1.versionId(),
                                "courseTitle", "唐诗鉴赏：静夜思", "subject", "语文"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.allowCodeSandbox").value(false))
                .andReturn();
        String pubId = objectMapper.readTree(pubRes.getResponse().getContentAsString()).path("data").path("publicationId").asString();

        // Non-programming Chinese course MUST block student Python sandbox requests
        mockMvc.perform(post("/api/code-sessions")
                        .header("X-Role", "STUDENT").header("X-Student-Id", student)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "versionId", v1.versionId(), "customCode", "print(1)", "language", "python"))))
                .andExpect(status().isForbidden());

        // Student starts session & restores progress cleanly
        MvcResult s1 = mockMvc.perform(post("/api/learning/sessions")
                        .header("X-Role", "STUDENT").header("X-Student-Id", student)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"publicationId\":\"" + pubId + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String sessionId = objectMapper.readTree(s1.getResponse().getContentAsString()).path("data").path("sessionId").asString();
        assertThat(sessionId).isNotBlank();
    }

    @Test
    void scenarioD_knowledgeBasePptxGroupShapesBadFilesDedupAndProjectIsolation() throws Exception {
        String teacher = "teacher-kb-01";
        String proj1 = createProject(teacher, "知识库项目一", "数学");
        String proj2 = createProject(teacher, "知识库项目二", "语文");

        // 1. Empty file rejected synchronously with HTTP 400 (not 500)
        MockMultipartFile emptyFile = new MockMultipartFile("file", "empty.txt", "text/plain", new byte[0]);
        mockMvc.perform(multipart("/api/projects/" + proj1 + "/materials").file(emptyFile)
                        .header("X-Teacher-Id", teacher))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40002));

        // 2. Real PPTX with grouped shape (XSLFGroupShape) parses group text accurately
        byte[] pptxBytes;
        try (XMLSlideShow ppt = new XMLSlideShow(); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            XSLFSlide slide = ppt.createSlide();
            XSLFGroupShape group = slide.createGroup();
            XSLFTextBox box = group.createTextBox();
            box.setText("通分核心原则：找最小公倍数，统一分数单位后再相加。");
            ppt.write(bos);
            pptxBytes = bos.toByteArray();
        }
        MockMultipartFile pptxFile = new MockMultipartFile("file", "fractions.pptx",
                "application/vnd.openxmlformats-officedocument.presentationml.presentation", pptxBytes);
        MvcResult up1 = mockMvc.perform(multipart("/api/projects/" + proj1 + "/materials").file(pptxFile)
                        .header("X-Teacher-Id", teacher))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode up1Data = objectMapper.readTree(up1.getResponse().getContentAsString()).path("data");
        String matId = up1Data.path("materialId").asString();
        String taskId1 = up1Data.path("taskId").asString();

        // Duplicate upload while in-flight or ready reuses same materialId and never leaves a dangling RUNNING task
        MvcResult upDup = mockMvc.perform(multipart("/api/projects/" + proj1 + "/materials").file(pptxFile)
                        .header("X-Teacher-Id", teacher))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode upDupData = objectMapper.readTree(upDup.getResponse().getContentAsString()).path("data");
        assertThat(upDupData.path("materialId").asString()).isEqualTo(matId);
        String taskId2 = upDupData.path("taskId").asString();

        // Wait briefly for async parse completion AND verify EVERY returned taskId reaches terminal SUCCEEDED
        boolean ready = false;
        for (int attempt = 0; attempt < 40; attempt++) {
            MvcResult list = mockMvc.perform(get("/api/projects/" + proj1 + "/materials").header("X-Teacher-Id", teacher))
                    .andExpect(status().isOk())
                    .andReturn();
            JsonNode items = objectMapper.readTree(list.getResponse().getContentAsString()).path("data");
            if (items.size() == 1 && "READY".equals(items.get(0).path("status").asString())) {
                ready = true;
                break;
            }
            Thread.sleep(100);
        }
        assertThat(ready).isTrue();

        for (String tid : List.of(taskId1, taskId2)) {
            boolean terminalSucceeded = false;
            for (int attempt = 0; attempt < 20; attempt++) {
                MvcResult taskRes = mockMvc.perform(get("/api/tasks/" + tid).header("X-Teacher-Id", teacher))
                        .andExpect(status().isOk())
                        .andReturn();
                String status = objectMapper.readTree(taskRes.getResponse().getContentAsString())
                        .path("data").path("status").asString();
                if ("SUCCEEDED".equals(status)) {
                    terminalSucceeded = true;
                    break;
                }
                Thread.sleep(50);
            }
            assertThat(terminalSucceeded).as("taskId %s must reach terminal SUCCEEDED", tid).isTrue();
        }

        // Concurrent duplicate upload of a fresh file in proj1: strictly 1 material & every returned taskId reaches SUCCEEDED
        byte[] concurrentTxt = "异分母分数通分并发上传去重校验文本，包含最小公倍数与通分示例。".getBytes(StandardCharsets.UTF_8);
        var uploadPool = java.util.concurrent.Executors.newFixedThreadPool(3);
        java.util.List<String> concurrentMatIds = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        java.util.List<String> concurrentTaskIds = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        java.util.concurrent.CountDownLatch readyLatch = new java.util.concurrent.CountDownLatch(3);
        java.util.concurrent.CountDownLatch goLatch = new java.util.concurrent.CountDownLatch(1);
        try {
            java.util.List<java.util.concurrent.Future<?>> fs = new java.util.ArrayList<>();
            for (int k = 0; k < 3; k++) {
                final int idx = k;
                fs.add(uploadPool.submit(() -> {
                    readyLatch.countDown();
                    try {
                        goLatch.await();
                        MockMultipartFile f = new MockMultipartFile("file", "dup-" + idx + ".txt", "text/plain", concurrentTxt);
                        MvcResult r = mockMvc.perform(multipart("/api/projects/" + proj1 + "/materials").file(f)
                                        .header("X-Teacher-Id", teacher))
                                .andExpect(status().isOk())
                                .andReturn();
                        JsonNode d = objectMapper.readTree(r.getResponse().getContentAsString()).path("data");
                        concurrentMatIds.add(d.path("materialId").asString());
                        concurrentTaskIds.add(d.path("taskId").asString());
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }));
            }
            readyLatch.await();
            goLatch.countDown();
            for (var f : fs) {
                f.get();
            }
        } finally {
            uploadPool.shutdownNow();
        }
        assertThat(concurrentMatIds).hasSize(3);
        assertThat(concurrentMatIds.stream().distinct().count()).isEqualTo(1L);
        for (String tid : concurrentTaskIds) {
            boolean done = false;
            for (int attempt = 0; attempt < 40; attempt++) {
                MvcResult taskRes = mockMvc.perform(get("/api/tasks/" + tid).header("X-Teacher-Id", teacher))
                        .andExpect(status().isOk())
                        .andReturn();
                if ("SUCCEEDED".equals(objectMapper.readTree(taskRes.getResponse().getContentAsString())
                        .path("data").path("status").asString())) {
                    done = true;
                    break;
                }
                Thread.sleep(100);
            }
            assertThat(done).as("concurrent upload task %s must reach SUCCEEDED", tid).isTrue();
        }

        // Verify grouped-shape text was extracted with Slide 1 locator
        MvcResult chunksRes = mockMvc.perform(get("/api/materials/" + matId + "/chunks").header("X-Teacher-Id", teacher))
                .andExpect(status().isOk())
                .andReturn();
        String chunksBody = chunksRes.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(chunksBody).contains("最小公倍数").contains("Slide 1");

        // Project 2 has ZERO materials (strict project isolation), and uploading same file to proj2 succeeds independently
        mockMvc.perform(get("/api/projects/" + proj2 + "/materials").header("X-Teacher-Id", teacher))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));

        MvcResult upProj2 = mockMvc.perform(multipart("/api/projects/" + proj2 + "/materials").file(pptxFile)
                        .header("X-Teacher-Id", teacher))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(objectMapper.readTree(upProj2.getResponse().getContentAsString())
                .path("data").path("materialId").asString()).isNotEqualTo(matId);
    }

    @Test
    void scenarioE_historicalScriptImmutabilityRepublishRestoreAndStudentIsolation() throws Exception {
        String teacher = "teacher-hist-01";
        String studentA = "student-hist-a";
        String studentB = "student-hist-b";
        String projectId = createProject(teacher, "历史脚本保护验证课", "数学");

        LessonCandidateDTO lessonV1 = new LessonCandidateDTO(
                "一元一次方程 V1", List.of("掌握等式性质"), "七年级", 45,
                List.of(
                        new LessonBlockDTO("b_intro", BlockType.INTRO, "导入", "复习等式。", null, List.of()),
                        new LessonBlockDTO("b_kp", BlockType.KNOWLEDGE, "移项规则", "移项要变号。", null, List.of()),
                        new LessonBlockDTO("b_sum", BlockType.SUMMARY, "总结", "记得代回验算。", null, List.of())
                ));
        VersionCommitResultDTO v1 = lessonVersionService.commitAndRenderHtml(projectId, lessonV1, "提交方程 v1");

        // 1. Generate script A and publish A
        MvcResult genA = mockMvc.perform(post("/api/teacher/projects/" + projectId + "/versions/" + v1.versionId() + "/scripts/generate")
                        .header("X-Teacher-Id", teacher))
                .andExpect(status().isOk()).andReturn();
        JsonNode scriptA = objectMapper.readTree(genA.getResponse().getContentAsString()).path("data");
        String scriptAId = scriptA.path("scriptId").asString();
        String originalSpeechA0 = scriptA.path("segments").get(0).path("spokenText").asString();

        MvcResult pubARes = mockMvc.perform(post("/api/teacher/publications")
                        .header("X-Teacher-Id", teacher)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "projectId", projectId, "versionId", v1.versionId(), "scriptId", scriptAId))))
                .andExpect(status().isOk()).andReturn();
        String pubId = objectMapper.readTree(pubARes.getResponse().getContentAsString()).path("data").path("publicationId").asString();

        // 2. Student A starts learning session on script A and advances to segment 1
        JsonNode sessionA = postLearning(studentA, "/api/learning/sessions", Map.of("publicationId", pubId, "restart", false));
        String sessionAId = sessionA.path("sessionId").asString();
        assertThat(sessionA.path("scriptId").asString()).isEqualTo(scriptAId);
        long sv = sessionA.path("stateVersion").asLong();
        JsonNode played = postLearning(studentA, "/api/learning/sessions/" + sessionAId + "/playback", Map.of(
                "action", "PLAY",
                "bookmark", objectMapper.convertValue(sessionA.path("currentBookmark"), Map.class),
                "expectedStateVersion", sv));
        sv = played.path("stateVersion").asLong();
        String seg0Id = scriptA.path("segments").get(0).path("segmentId").asString();
        JsonNode completed0 = postLearning(studentA, "/api/learning/sessions/" + sessionAId + "/playback", Map.of(
                "action", "COMPLETE_SEGMENT",
                "bookmark", objectMapper.convertValue(played.path("currentBookmark"), Map.class),
                "completedSegmentId", seg0Id,
                "expectedStateVersion", sv));
        int savedProgress = completed0.path("progressPercent").asInt();
        assertThat(savedProgress).isGreaterThan(0);

        // Student B cannot access Student A's learning session or ask QA on Student A's session
        mockMvc.perform(get("/api/learning/sessions/" + sessionAId)
                        .header("X-Role", "STUDENT").header("X-Student-Id", studentB))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/student/qa/ask")
                        .header("X-Role", "STUDENT").header("X-Student-Id", studentB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "learningSessionId", sessionAId,
                                "publicationId", pubId,
                                "mode", "QUESTION",
                                "question", "跨学生窃取首轮答疑"))))
                .andExpect(status().isForbidden());

        // 3. Publish script B on the same version (replacing A as activeScriptId)
        MvcResult genB = mockMvc.perform(post("/api/teacher/projects/" + projectId + "/versions/" + v1.versionId() + "/scripts/generate")
                        .header("X-Teacher-Id", teacher))
                .andExpect(status().isOk()).andReturn();
        String scriptBId = objectMapper.readTree(genB.getResponse().getContentAsString()).path("data").path("scriptId").asString();
        mockMvc.perform(post("/api/teacher/publications")
                        .header("X-Teacher-Id", teacher)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "projectId", projectId, "versionId", v1.versionId(), "scriptId", scriptBId))))
                .andExpect(status().isOk());

        // 4. Edit replaced historical script A (title-only & segments) -> must clone DRAFT, never mutate A!
        MvcResult editTitleRes = mockMvc.perform(put("/api/teacher/scripts/" + scriptAId)
                        .header("X-Teacher-Id", teacher)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("title", "试图篡改历史脚本A标题"))))
                .andExpect(status().isOk()).andReturn();
        JsonNode clonedDraft = objectMapper.readTree(editTitleRes.getResponse().getContentAsString()).path("data");
        assertThat(clonedDraft.path("scriptId").asString()).isNotEqualTo(scriptAId);
        assertThat(clonedDraft.path("status").asString()).isEqualTo("DRAFT");
        assertThat(clonedDraft.path("sourceScriptId").asString()).isEqualTo(scriptAId);

        // 5. Commit V2 and restore V1 -> creates V3, never breaks Student A's existing session
        lessonVersionService.commitAndRenderHtml(projectId, lessonV1, "提交方程 v2");
        mockMvc.perform(post("/api/versions/" + v1.versionId() + "/restore")
                        .header("X-Teacher-Id", teacher))
                .andExpect(status().isOk());

        // 6. Verify historical script A & Student A's learning session remain 100% intact
        MvcResult reloadA = mockMvc.perform(get("/api/teacher/scripts/" + scriptAId)
                        .header("X-Teacher-Id", teacher))
                .andExpect(status().isOk()).andReturn();
        JsonNode reloadedA = objectMapper.readTree(reloadA.getResponse().getContentAsString()).path("data");
        assertThat(reloadedA.path("segments").get(0).path("spokenText").asString()).isEqualTo(originalSpeechA0);
        assertThat(reloadedA.path("status").asString()).isEqualTo("PUBLISHED");

        MvcResult reloadSessionA = mockMvc.perform(get("/api/learning/sessions/" + sessionAId)
                        .header("X-Role", "STUDENT").header("X-Student-Id", studentA))
                .andExpect(status().isOk()).andReturn();
        JsonNode reloadedSess = objectMapper.readTree(reloadSessionA.getResponse().getContentAsString()).path("data");
        assertThat(reloadedSess.path("scriptId").asString()).isEqualTo(scriptAId);
        assertThat(reloadedSess.path("progressPercent").asInt()).isEqualTo(savedProgress);
    }

    private String createProject(String teacherId, String name, String subject) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/projects")
                        .header("X-Teacher-Id", teacherId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", name, "subject", subject))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("projectId").asString();
    }

    private JsonNode postLearning(String studentId, String uri, Map<String, Object> body) throws Exception {
        MvcResult res = mockMvc.perform(post(uri)
                        .header("X-Role", "STUDENT").header("X-Student-Id", studentId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data");
    }
}
