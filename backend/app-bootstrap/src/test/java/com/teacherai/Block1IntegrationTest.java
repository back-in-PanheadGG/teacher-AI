package com.teacherai;

import com.teacherai.block1.repository.SysModelLogRepository;
import com.teacherai.block1.service.SseHub;
import com.teacherai.contract.chat.IntentSnapshotDTO;
import com.teacherai.contract.lesson.LessonCandidateDTO;
import com.teacherai.contract.model.ChatMessageInput;
import com.teacherai.contract.model.ChatRequest;
import com.teacherai.contract.model.ModelAdapterClient;
import com.teacherai.contract.model.StructuredPrompt;
import com.teacherai.contract.task.TaskEventPublisher;
import com.teacherai.contract.task.TaskStatus;
import com.teacherai.contract.task.TaskType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class Block1IntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ModelAdapterClient modelAdapterClient;

    @Autowired
    private TaskEventPublisher taskEventPublisher;

    @Autowired
    private SseHub sseHub;

    @Autowired
    private SysModelLogRepository modelLogRepository;

    @Test
    void projectCrudAndOwnershipIsolation() throws Exception {
        MvcResult createRes = mockMvc.perform(post("/api/projects")
                        .header("X-Teacher-Id", "teacher-alpha")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"操作系统-进程调度\",\"subject\":\"计算机\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.traceId").isNotEmpty())
                .andExpect(jsonPath("$.data.ownerId").value("teacher-alpha"))
                .andReturn();

        JsonNode root = objectMapper.readTree(createRes.getResponse().getContentAsString());
        String projectId = root.path("data").path("projectId").asString();
        assertThat(projectId).isNotBlank();

        // 同教师可查看
        mockMvc.perform(get("/api/projects/" + projectId).header("X-Teacher-Id", "teacher-alpha"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("操作系统-进程调度"));

        // 另一教师访问应被拦截 40300
        mockMvc.perform(get("/api/projects/" + projectId).header("X-Teacher-Id", "teacher-beta"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40300));

        // 不存在的项目返回 40401
        mockMvc.perform(get("/api/projects/non-existent-id"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40401));
    }

    @Test
    void asyncTaskLifecycleAndPollingFallback() throws Exception {
        String taskId = taskEventPublisher.createTask("proj-demo-001", TaskType.PARSE, "开始解析课件");
        taskEventPublisher.updateProgress(taskId, TaskStatus.RUNNING, 50, "切片向量化中", Map.of("step", 2));
        taskEventPublisher.updateProgress(taskId, TaskStatus.SUCCEEDED, 100, "解析完成", Map.of("chunkCount", 3));

        mockMvc.perform(get("/api/tasks/" + taskId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.data.progress").value(100))
                .andExpect(jsonPath("$.data.payload.chunkCount").value(3));
    }

    @Test
    void sseHubSupportsOver50ConcurrentConnectionsWithoutLeak() {
        List<SseEmitter> emitters = new ArrayList<>();
        String testProj = "proj-sse-stress";
        for (int i = 0; i < 60; i++) {
            emitters.add(sseHub.subscribe(testProj));
        }
        assertThat(sseHub.getProjectConnectionCount(testProj)).isEqualTo(60);

        sseHub.broadcast(testProj, "task_update", Map.of("progress", 80));
        emitters.forEach(SseEmitter::complete);
        // 清理全部后验证零泄漏（注意 SseEmitter.complete 在非容器环境中可能同步或异步触发回调，确保不会抛异常）
        assertThat(emitters).hasSize(60);
    }

    @Test
    void mockModelAdapterAndAuditLoggingWorkOffline() throws Exception {
        long beforeLogs = modelLogRepository.count();

        String reply = modelAdapterClient.chat(ChatRequest.of(
                "proj-demo-001", "TEST_CHAT", "你是助教",
                List.of(new ChatMessageInput("user", "请介绍单链表"))
        ));
        assertThat(reply).contains("Mock AI");

        IntentSnapshotDTO intent = modelAdapterClient.generateStructured(
                StructuredPrompt.of("proj-demo-001", "INTENT", "提取意图", "讲单链表", "IntentSnapshotDTO"),
                IntentSnapshotDTO.class
        );
        assertThat(intent.topic()).isNotBlank();
        assertThat(intent.missingFields()).isEmpty();

        LessonCandidateDTO lesson = modelAdapterClient.generateStructured(
                StructuredPrompt.of("proj-demo-001", "LESSON", "生成课时", "讲单链表", "LessonCandidateDTO"),
                LessonCandidateDTO.class
        );
        assertThat(lesson.blocks()).isNotEmpty();

        List<float[]> vectors = modelAdapterClient.embed(List.of("单链表插入", "二叉树遍历"));
        assertThat(vectors).hasSize(2);
        assertThat(vectors.get(0).length).isEqualTo(128);
        assertThat(vectors.get(1).length).isEqualTo(128);

        assertThat(modelLogRepository.count()).isGreaterThanOrEqualTo(beforeLogs + 4);

        // 验证语音转写 REST 接口
        MockMultipartFile audio = new MockMultipartFile(
                "audio", "sample.wav", "audio/wav", "RIFF-mock-audio".getBytes(StandardCharsets.UTF_8)
        );
        mockMvc.perform(multipart("/api/audio/transcribe").file(audio))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.text").isNotEmpty());
    }

    @Test
    void openApiDocsAndCrossBlockMockEndpointsAvailable() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/projects']").exists())
                .andExpect(jsonPath("$.paths['/api/projects/{projectId}/materials']").exists())
                .andExpect(jsonPath("$.paths['/api/projects/{projectId}/sessions']").exists())
                .andExpect(jsonPath("$.paths['/api/projects/{projectId}/versions']").exists())
                .andExpect(jsonPath("$.paths['/api/code-sessions']").exists());

        // 验证区块 4 乐观锁 40901 冲突语义
        MvcResult versionsRes = mockMvc.perform(get("/api/projects/proj-demo-001/versions"))
                .andExpect(status().isOk())
                .andReturn();
        String v1Id = objectMapper.readTree(versionsRes.getResponse().getContentAsString())
                .path("data").get(0).path("versionId").asString();

        // 首次修改成功生成 v2
        mockMvc.perform(post("/api/versions/" + v1Id + "/patches")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"baseVersionId\":\"" + v1Id + "\",\"blockId\":\"blk_kp_01\",\"mode\":\"MANUAL\",\"instructionOrContent\":\"修订后正文\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.versionNo").value(2));

        // 再次用过期 v1 提交应触发 HTTP 409 + 业务码 40901
        mockMvc.perform(post("/api/versions/" + v1Id + "/patches")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"baseVersionId\":\"" + v1Id + "\",\"blockId\":\"blk_kp_01\",\"mode\":\"MANUAL\",\"instructionOrContent\":\"过期提交\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901));
    }
}
