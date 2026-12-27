package com.teacherai;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 全链路 10 大验收场景端到端集成测试（覆盖 Block 1~8 真实 Spring Boot 装配）。
 */
@SpringBootTest(properties = {
        "teacherai.mock.block1-ai=true",
        "app.ai.mock=true",
        "teacherai.mock.block2-rag=false",
        "teacherai.mock.block3-chat=false",
        "teacherai.mock.block4-lesson=false",
        "teacherai.mock.block5-runtime=true",
        "app.infra.seed-demo-project=true",
        "app.tts.provider=auto"
})
@AutoConfigureMockMvc
class SmartCourseEndToEndIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void scenarios1To7_fullBinarySearchTeachingLoopAndRefreshRecovery() throws Exception {
        // === 场景 1：教师建项、上传课件、生成二分查找课程、生成并编辑脚本、发布课程 ===
        String projectId = createProject("teacher-e2e-1", "二分查找互动智课", "数据结构与算法");

        // 上传真实文本课件（Block 2 真实解析与切片）
        MockMultipartFile material = new MockMultipartFile(
                "file",
                "binary_search_notes.md",
                "text/markdown",
                ("# 二分查找核心讲义\n\n"
                        + "在有序数组中，使用闭区间 [left, right] 进行二分查找。\n"
                        + "当 nums[mid] < target 时，因为 mid 位置已经比较过且不等于目标值，必须更新 left = mid + 1，否则当 left == mid 时会陷入死循环。\n"
                        + "同理当 nums[mid] > target 时，更新 right = mid - 1。时间复杂度为 O(log n)。\n")
                        .getBytes(StandardCharsets.UTF_8));
        MvcResult uploadRes = mockMvc.perform(multipart("/api/projects/{id}/materials", projectId)
                        .file(material)
                        .param("usageTag", "MAIN_CONTENT")
                        .header("X-Teacher-Id", "teacher-e2e-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        String materialId = data(uploadRes).path("materialId").asString();
        waitForMaterialReady("teacher-e2e-1", projectId, materialId);

        // 教师发起备课会话并生成二分查找课程（Block 3 + Block 4 真实持久化）
        String sessionId = createPrepSession("teacher-e2e-1", projectId);
        sendPrepMessage("teacher-e2e-1", sessionId,
                "准备一节45分钟的二分查找算法精讲课，面向大二本科生，包含代码实验演示，重点讲清循环不变量和 left = mid + 1。");
        String versionV1 = generateLessonAndAwait("teacher-e2e-1", projectId, sessionId);

        // 校验生成的二分查找课程包含真实 CODE 块与 mid+1
        JsonNode v1Snap = getVersion("teacher-e2e-1", versionV1);
        assertTrue(v1Snap.toString().contains("mid + 1"), "二分查找课程应包含 mid + 1 核心代码");

        // 教师生成讲授脚本（Block 6）并编辑保存 APPROVED
        MvcResult scriptRes = mockMvc.perform(post("/api/teacher/projects/{p}/versions/{v}/scripts/generate", projectId, versionV1)
                        .header("X-Teacher-Id", "teacher-e2e-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        JsonNode scriptNode = data(scriptRes);
        String scriptId = scriptNode.path("scriptId").asString();
        assertTrue(scriptNode.path("segments").size() >= 3);

        // 编辑第一段开场白
        JsonNode firstSeg = scriptNode.path("segments").get(0);
        Map<String, Object> editReq = Map.of(
                "title", "二分查找精讲（教师定制版）",
                "status", "APPROVED",
                "segments", List.of(
                        Map.of("segmentId", firstSeg.path("segmentId").asString(),
                                "blockId", firstSeg.path("blockId").asString(),
                                "knowledgePoint", firstSeg.path("knowledgePoint").asString(),
                                "role", firstSeg.path("role").asString(),
                                "title", firstSeg.path("title").asString(),
                                "spokenText", "同学们好！今天我们来彻底搞懂二分查找，尤其是为什么左边界要写成 left = mid + 1。",
                                "citedChunkIds", List.of()),
                        segmentToEditMap(scriptNode.path("segments").get(1)),
                        segmentToEditMap(scriptNode.path("segments").get(Math.min(2, scriptNode.path("segments").size() - 1)))
                ));
        mockMvc.perform(put("/api/teacher/scripts/{scriptId}", scriptId)
                        .header("X-Teacher-Id", "teacher-e2e-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(editReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"));

        // 教师发布该指定不可变版本
        MvcResult pubRes = mockMvc.perform(post("/api/teacher/publications")
                        .header("X-Teacher-Id", "teacher-e2e-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "projectId", projectId,
                                "versionId", versionV1,
                                "scriptId", scriptId,
                                "courseTitle", "二分查找精讲",
                                "subject", "数据结构与算法",
                                "description", "涵盖边界分析与断点调试"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.data.allowCodeSandbox").value(true))
                .andReturn();
        String pubId = data(pubRes).path("publicationId").asString();

        // === 场景 2：学生进入课程、获取结构化讲授脚本、检查 TTS 诚实降级状态、自动推进讲授 ===
        mockMvc.perform(get("/api/tts/status")
                        .header("X-Role", "STUDENT")
                        .header("X-Student-Id", "student-e2e-alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.configured").value(false))
                .andExpect(jsonPath("$.data.browserFallbackSupported").value(true));

        MvcResult pkgRes = mockMvc.perform(get("/api/student/courses/{pubId}", pubId)
                        .header("X-Role", "STUDENT")
                        .header("X-Student-Id", "student-e2e-alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.publication.publicationId").value(pubId))
                .andExpect(jsonPath("$.data.script.segments").isArray())
                .andReturn();
        JsonNode pkg = data(pkgRes);
        JsonNode codeSeg = pkg.path("script").path("segments").get(1);
        int codeSegIdx = 1;

        MvcResult startRes = mockMvc.perform(post("/api/learning/sessions")
                        .header("X-Role", "STUDENT")
                        .header("X-Student-Id", "student-e2e-alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("publicationId", pubId))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("IDLE"))
                .andReturn();
        String learnSessionId = data(startRes).path("sessionId").asString();
        long ver = data(startRes).path("stateVersion").asLong();

        // 开始播放并推进到第 2 段代码讲解位置
        Map<String, Object> codeBookmark = Map.of(
                "versionId", versionV1,
                "scriptId", scriptId,
                "blockId", codeSeg.path("blockId").asString(),
                "knowledgePoint", codeSeg.path("knowledgePoint").asString(),
                "segmentIndex", codeSegIdx,
                "sentenceIndex", 0,
                "offsetMs", 1200,
                "playbackRate", 1.25);
        MvcResult playRes = mockMvc.perform(post("/api/learning/sessions/{id}/playback", learnSessionId)
                        .header("X-Role", "STUDENT")
                        .header("X-Student-Id", "student-e2e-alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "action", "PLAY",
                                "bookmark", codeBookmark,
                                "playbackRate", 1.25,
                                "expectedStateVersion", ver))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("PLAYING"))
                .andReturn();
        ver = data(playRes).path("stateVersion").asLong();

        // === 场景 3 & 4：讲解二分查找时打断询问“为什么这里要使用mid+1？”，暂停锁锚点并多轮答疑 ===
        MvcResult intRes = mockMvc.perform(post("/api/learning/sessions/{id}/interrupt", learnSessionId)
                        .header("X-Role", "STUDENT")
                        .header("X-Student-Id", "student-e2e-alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "bookmark", codeBookmark,
                                "reason", "为什么这里要使用mid+1？",
                                "expectedStateVersion", ver))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("ANSWERING"))
                .andExpect(jsonPath("$.data.resumeAnchor.segmentIndex").value(codeSegIdx))
                .andExpect(jsonPath("$.data.resumeAnchor.offsetMs").value(1200))
                .andReturn();
        ver = data(intRes).path("stateVersion").asLong();

        // 首轮答疑（Block 7）
        MvcResult qaRes1 = mockMvc.perform(post("/api/student/qa/ask")
                        .header("X-Role", "STUDENT")
                        .header("X-Student-Id", "student-e2e-alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "learningSessionId", learnSessionId,
                                "publicationId", pubId,
                                "mode", "QUESTION",
                                "question", "为什么这里要使用mid+1？",
                                "inputType", "TEXT",
                                "anchor", Map.ofEntries(
                                        Map.entry("publicationId", pubId),
                                        Map.entry("projectId", projectId),
                                        Map.entry("versionId", versionV1),
                                        Map.entry("scriptId", scriptId),
                                        Map.entry("blockId", codeSeg.path("blockId").asString()),
                                        Map.entry("blockTitle", codeSeg.path("title").asString()),
                                        Map.entry("knowledgePoint", codeSeg.path("knowledgePoint").asString()),
                                        Map.entry("segmentIndex", codeSegIdx),
                                        Map.entry("sentenceIndex", 0),
                                        Map.entry("spokenSnippet", codeSeg.path("spokenText").asString()),
                                        Map.entry("codeSnippet", "left = mid + 1"))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.answer", containsString("mid")))
                .andReturn();
        String turn1Id = data(qaRes1).path("turnId").asString();

        // 连续追问（举例解释）
        mockMvc.perform(post("/api/student/qa/ask")
                        .header("X-Role", "STUDENT")
                        .header("X-Student-Id", "student-e2e-alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "learningSessionId", learnSessionId,
                                "publicationId", pubId,
                                "mode", "EXAMPLE",
                                "question", "能举个具体数组例子说明吗？",
                                "inputType", "TEXT",
                                "anchor", Map.ofEntries(
                                        Map.entry("publicationId", pubId),
                                        Map.entry("projectId", projectId),
                                        Map.entry("versionId", versionV1),
                                        Map.entry("scriptId", scriptId),
                                        Map.entry("blockId", codeSeg.path("blockId").asString()),
                                        Map.entry("blockTitle", codeSeg.path("title").asString()),
                                        Map.entry("knowledgePoint", codeSeg.path("knowledgePoint").asString()),
                                        Map.entry("segmentIndex", codeSegIdx),
                                        Map.entry("sentenceIndex", 0),
                                        Map.entry("spokenSnippet", ""),
                                        Map.entry("codeSnippet", ""))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mode").value("EXAMPLE"));

        // === 场景 5：学生表示仍未理解 -> 补讲案例 + 互动小测 -> 提交小测判分 ===
        MvcResult assessRes = mockMvc.perform(post("/api/learning/sessions/{id}/assess", learnSessionId)
                        .header("X-Role", "STUDENT")
                        .header("X-Student-Id", "student-e2e-alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "turnId", turn1Id,
                                "studentFeedback", "我还是不太明白为什么不能写left=mid",
                                "explicitSignal", "NOT_UNDERSTOOD",
                                "expectedStateVersion", ver))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("SUPPLEMENTING"))
                .andExpect(jsonPath("$.data.activeSupplement.miniQuiz.quizId").isNotEmpty())
                .andExpect(jsonPath("$.data.activeSupplement.miniQuiz.correctKey").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.data.activeSupplement.miniQuiz.explanation").doesNotHaveJsonPath())
                .andReturn();
        JsonNode suppSession = data(assessRes);
        ver = suppSession.path("stateVersion").asLong();
        String quizId = suppSession.path("activeSupplement").path("miniQuiz").path("quizId").asString();
        mockMvc.perform(get("/api/learning/sessions/{id}", learnSessionId)
                        .header("X-Role", "STUDENT").header("X-Student-Id", "student-e2e-alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.activeSupplement.miniQuiz.quizId").value(quizId))
                .andExpect(jsonPath("$.data.activeSupplement.miniQuiz.correctKey").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.data.activeSupplement.miniQuiz.explanation").doesNotHaveJsonPath());

        MvcResult quizRes = mockMvc.perform(post("/api/learning/sessions/{id}/quiz-submit", learnSessionId)
                        .header("X-Role", "STUDENT")
                        .header("X-Student-Id", "student-e2e-alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "quizId", quizId,
                                "blockId", codeSeg.path("blockId").asString(),
                                "selectedKey", "B",
                                "expectedStateVersion", ver))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.correct").value(true))
                .andExpect(jsonPath("$.data.session.state").value("RESUMING"))
                .andReturn();
        ver = data(quizRes).path("session").path("stateVersion").asLong();

        // === 场景 6：学生理解后精准续接原讲授位置 ===
        MvcResult resumeRes = mockMvc.perform(post("/api/learning/sessions/{id}/resume", learnSessionId)
                        .header("X-Role", "STUDENT")
                        .header("X-Student-Id", "student-e2e-alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "skipSupplement", false,
                                "replayCurrentSegment", false,
                                "expectedStateVersion", ver))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("PLAYING"))
                .andExpect(jsonPath("$.data.currentBookmark.segmentIndex").value(codeSegIdx))
                .andExpect(jsonPath("$.data.currentBookmark.offsetMs").value(1200))
                .andExpect(jsonPath("$.data.resumeBridgeText").isNotEmpty())
                .andReturn();
        long afterResumeVer = data(resumeRes).path("stateVersion").asLong();

        // === 场景 7：刷新页面后精准恢复学习进度与问答历史 ===
        mockMvc.perform(post("/api/learning/sessions")
                        .header("X-Role", "STUDENT")
                        .header("X-Student-Id", "student-e2e-alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("publicationId", pubId))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sessionId").value(learnSessionId))
                .andExpect(jsonPath("$.data.stateVersion").value(afterResumeVer))
                .andExpect(jsonPath("$.data.currentBookmark.segmentIndex").value(codeSegIdx))
                .andExpect(jsonPath("$.data.currentBookmark.offsetMs").value(1200));

        mockMvc.perform(get("/api/student/qa/sessions/{id}/turns", learnSessionId)
                        .header("X-Role", "STUDENT")
                        .header("X-Student-Id", "student-e2e-alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));

        // === 场景 9：多学生、多版本隔离 + 教师改版不覆盖已发布课程 ===
        // 9a: 学生 Bob 无法读取 Alice 的学习会话或答疑记录（40300）
        mockMvc.perform(get("/api/learning/sessions/{id}", learnSessionId)
                        .header("X-Role", "STUDENT")
                        .header("X-Student-Id", "student-e2e-bob"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40300));
        mockMvc.perform(get("/api/student/qa/sessions/{id}/turns", learnSessionId)
                        .header("X-Role", "STUDENT")
                        .header("X-Student-Id", "student-e2e-bob"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40300));

        // 9b: 教师局部改写生成 v2，但已发布的 pubId 仍严格锁定 v1，Alice 的历史会话不受影响！
        String targetBlockId = v1Snap.path("blocks").get(0).path("blockId").asString();
        MvcResult patchRes = mockMvc.perform(post("/api/versions/{v}/patches", versionV1)
                        .header("X-Teacher-Id", "teacher-e2e-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "baseVersionId", versionV1,
                                "blockId", targetBlockId,
                                "mode", "MANUAL",
                                "instructionOrContent", "## 更新后的 v2 导语\n这是新版教师修改内容"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.versionNo").value(2))
                .andReturn();
        String versionV2 = data(patchRes).path("versionId").asString();
        assertNotEquals(versionV1, versionV2);

        // 校验已发布课程仍锁定 v1，且 Alice 会话仍锁定 v1
        mockMvc.perform(get("/api/student/courses/{pubId}", pubId)
                        .header("X-Role", "STUDENT")
                        .header("X-Student-Id", "student-e2e-alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.publication.versionId").value(versionV1));
        mockMvc.perform(get("/api/learning/sessions/{id}", learnSessionId)
                        .header("X-Role", "STUDENT")
                        .header("X-Student-Id", "student-e2e-alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.versionId").value(versionV1));

        // === 场景 10：现有教师备课导出（HTML/PPTX/DOCX）及教师会话零污染回归 ===
        for (String fmt : List.of("HTML", "PPTX", "DOCX")) {
            MvcResult asyncRes = mockMvc.perform(post("/api/versions/{v}/exports", versionV2)
                            .header("X-Teacher-Id", "teacher-e2e-1")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("format", fmt))))
                    .andExpect(request().asyncStarted())
                    .andReturn();
            mockMvc.perform(asyncDispatch(asyncRes))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.downloadUrl").isNotEmpty());
        }
        // 教师备课会话中不应出现学生答疑消息
        MvcResult teacherMsgs = mockMvc.perform(get("/api/sessions/{sid}/messages", sessionId)
                        .header("X-Teacher-Id", "teacher-e2e-1"))
                .andExpect(status().isOk())
                .andReturn();
        assertFalse(teacherMsgs.getResponse().getContentAsString().contains("能举个具体数组例子说明吗"),
                "学生问答绝不能污染教师备课会话");
    }

    @Test
    void scenario8_mathAndChineseCoursesHaveNoCodeDebugBlockAndRejectSandbox() throws Exception {
        for (String[] pair : List.of(
                new String[]{"高等数学极限与导数", "数学", "准备一节45分钟的高等数学极限与导数课，面向大一新生，重点讲解极限定义与求导法则。"},
                new String[]{"唐诗古诗词意象赏析", "语文", "准备一节45分钟的语文古诗词鉴赏课，面向大一通识学生，重点分析山水田园诗的意象与情感。"}
        )) {
            String pid = createProject("teacher-humanities", pair[0], pair[1]);
            String sid = createPrepSession("teacher-humanities", pid);
            sendPrepMessage("teacher-humanities", sid, pair[2]);
            String verId = generateLessonAndAwait("teacher-humanities", pid, sid);

            JsonNode snap = getVersion("teacher-humanities", verId);
            for (JsonNode b : snap.path("blocks")) {
                assertNotEquals("CODE", b.path("blockType").asString(),
                        pair[1] + "课程禁止出现无关 CODE 代码调试区块");
                assertTrue(b.path("codePayload").isMissingNode() || b.path("codePayload").isNull(),
                        pair[1] + "课程禁止携带 codePayload");
            }

            MvcResult pubRes = mockMvc.perform(post("/api/teacher/publications")
                            .header("X-Teacher-Id", "teacher-humanities")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "projectId", pid,
                                    "versionId", verId,
                                    "courseTitle", pair[0],
                                    "subject", pair[1]))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.allowCodeSandbox").value(false))
                    .andReturn();
            String pubId = data(pubRes).path("publicationId").asString();

            // 学生可正常听课
            mockMvc.perform(get("/api/student/courses/{pubId}", pubId)
                            .header("X-Role", "STUDENT")
                            .header("X-Student-Id", "student-lit-01"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.publication.allowCodeSandbox").value(false))
                    .andExpect(jsonPath("$.data.script.segments").isArray());

            // 学生对非编程课尝试创建代码调试会话必须被拒绝（40300）
            mockMvc.perform(post("/api/code-sessions")
                            .header("X-Role", "STUDENT")
                            .header("X-Student-Id", "student-lit-01")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "projectId", pid,
                                    "versionId", verId,
                                    "codeBlockId", "blk-any",
                                    "language", "python",
                                    "customCode", "print(1)"))))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(40300));
        }
    }

    private String createProject(String teacherId, String name, String subject) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/projects")
                        .header("X-Teacher-Id", teacherId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", name, "subject", subject))))
                .andExpect(status().isOk())
                .andReturn();
        return data(res).path("projectId").asString();
    }

    private String createPrepSession(String teacherId, String projectId) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/projects/{id}/sessions", projectId)
                        .header("X-Teacher-Id", teacherId))
                .andExpect(status().isOk())
                .andReturn();
        return data(res).path("sessionId").asString();
    }

    private void sendPrepMessage(String teacherId, String sessionId, String content) throws Exception {
        mockMvc.perform(post("/api/sessions/{id}/messages", sessionId)
                        .header("X-Teacher-Id", teacherId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("content", content, "inputType", "TEXT"))))
                .andExpect(status().isOk());
    }

    private String generateLessonAndAwait(String teacherId, String projectId, String sessionId) throws Exception {
        MvcResult genRes = mockMvc.perform(post("/api/sessions/{id}/generate", sessionId)
                        .header("X-Teacher-Id", teacherId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andReturn();
        String taskId = data(genRes).path("taskId").asString();
        long deadline = System.currentTimeMillis() + 15_000L;
        while (System.currentTimeMillis() < deadline) {
            MvcResult taskRes = mockMvc.perform(get("/api/tasks/{id}", taskId)
                            .header("X-Teacher-Id", teacherId))
                    .andExpect(status().isOk())
                    .andReturn();
            String status = data(taskRes).path("status").asString();
            if ("SUCCEEDED".equals(status)) {
                break;
            }
            if ("FAILED".equals(status)) {
                fail("Lesson generation failed: " + taskRes.getResponse().getContentAsString());
            }
            Thread.sleep(100);
        }
        MvcResult verListRes = mockMvc.perform(get("/api/projects/{id}/versions", projectId)
                        .header("X-Teacher-Id", teacherId))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode arr = data(verListRes);
        assertTrue(arr.size() >= 1, "应生成至少 1 个版本");
        return arr.get(arr.size() - 1).path("versionId").asString();
    }

    private void waitForMaterialReady(String teacherId, String projectId, String materialId) throws Exception {
        long deadline = System.currentTimeMillis() + 15_000L;
        while (System.currentTimeMillis() < deadline) {
            MvcResult res = mockMvc.perform(get("/api/projects/{id}/materials", projectId)
                            .header("X-Teacher-Id", teacherId))
                    .andExpect(status().isOk())
                    .andReturn();
            for (JsonNode m : data(res)) {
                if (materialId.equals(m.path("materialId").asString())) {
                    String st = m.path("status").asString();
                    if ("READY".equals(st)) return;
                    if ("FAILED".equals(st)) fail("Material parse failed: " + m);
                }
            }
            Thread.sleep(100);
        }
        fail("Material did not become READY in time");
    }

    private JsonNode getVersion(String teacherId, String versionId) throws Exception {
        MvcResult res = mockMvc.perform(get("/api/versions/{id}", versionId)
                        .header("X-Teacher-Id", teacherId))
                .andExpect(status().isOk())
                .andReturn();
        return data(res);
    }

    private JsonNode data(MvcResult res) throws Exception {
        return objectMapper.readTree(res.getResponse().getContentAsString(StandardCharsets.UTF_8)).path("data");
    }

    private Map<String, Object> segmentToEditMap(JsonNode seg) {
        return Map.of(
                "segmentId", seg.path("segmentId").asString(),
                "blockId", seg.path("blockId").asString(),
                "knowledgePoint", seg.path("knowledgePoint").asString(),
                "role", seg.path("role").asString(),
                "title", seg.path("title").asString(),
                "spokenText", seg.path("spokenText").asString(),
                "citedChunkIds", List.of());
    }
}
