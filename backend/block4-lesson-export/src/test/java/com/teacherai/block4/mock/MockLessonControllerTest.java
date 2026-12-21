package com.teacherai.block4.mock;

import com.jayway.jsonpath.JsonPath;
import com.teacherai.block4.TestLessons;
import com.teacherai.block4.render.LessonHtmlRenderer;
import com.teacherai.block4.validator.LessonQualityGateValidator;
import com.teacherai.contract.common.ProjectDTO;
import com.teacherai.contract.common.ProjectOwnershipChecker;
import com.teacherai.contract.lesson.VersionCommitResultDTO;
import com.teacherai.contract.task.TaskEventPublisher;
import com.teacherai.contract.task.TaskStatus;
import com.teacherai.contract.task.TaskType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class MockLessonControllerTest {

    private MockLessonVersionService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = new MockLessonVersionService(
                new NoopTaskPublisher(), new LessonQualityGateValidator(), new LessonHtmlRenderer());
        ProjectOwnershipChecker ownershipChecker = new ProjectOwnershipChecker() {
            @Override
            public ProjectDTO requireOwnedProject(String projectId) {
                return null;
            }

            @Override
            public boolean existsProject(String projectId) {
                return true;
            }
        };
        mockMvc = MockMvcBuilders.standaloneSetup(new com.teacherai.block4.controller.LessonController(service, ownershipChecker)).build();
    }

    @Test
    void previewEndpointAndHtmlExportDownloadAreByteIdentical() throws Exception {
        VersionCommitResultDTO commit = service.commitAndRenderHtml(
                "proj-http", TestLessons.validCandidate(), "通过 API 暴露的版本");
        String versionId = commit.versionId();

        MvcResult previewResult = mockMvc.perform(get("/api/versions/{versionId}/preview", versionId))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andReturn();
        byte[] previewBytes = previewResult.getResponse().getContentAsByteArray();
        assertEquals("text/html;charset=UTF-8", previewResult.getResponse().getContentType());
        String previewHtml = new String(previewBytes, StandardCharsets.UTF_8);
        assertTrue(previewHtml.contains("data-version-id=\"" + versionId + "\""));
        assertTrue(previewHtml.contains("data-gate=\"PASS\""));

        var pending = mockMvc.perform(post("/api/versions/{versionId}/exports", versionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"format\":\"HTML\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.request().asyncStarted()).andReturn();
        MvcResult exportResult = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch(pending))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.data.downloadUrl").isNotEmpty())
                .andReturn();
        String exportResponse = exportResult.getResponse().getContentAsString(StandardCharsets.UTF_8);
        String exportId = JsonPath.read(exportResponse, "$.data.exportId");

        MvcResult downloadResult = mockMvc.perform(get("/api/exports/{exportId}/download", exportId))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"lesson-v2.html\""))
                .andExpect(content().contentType("text/html;charset=UTF-8"))
                .andReturn();
        byte[] downloadBytes = downloadResult.getResponse().getContentAsByteArray();
        assertArrayEquals(previewBytes, downloadBytes);
        assertEquals(previewHtml, new String(downloadBytes, StandardCharsets.UTF_8));
        assertEquals(new String(service.getExportArtifact(exportId).bytes(), StandardCharsets.UTF_8),
                new String(downloadBytes, StandardCharsets.UTF_8));
    }

    @Test
    void versionEndpointReturnsSnapshotWithQualityGateAndGlossary() throws Exception {
        VersionCommitResultDTO commit = service.commitAndRenderHtml(
                "proj-http-view", TestLessons.validCandidate(), "查看快照");

        mockMvc.perform(get("/api/versions/{versionId}", commit.versionId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.versionId").value(commit.versionId()))
                .andExpect(jsonPath("$.data.versionNo").value(2))
                .andExpect(jsonPath("$.data.qualityGate.length()").value(6))
                .andExpect(jsonPath("$.data.qualityGate[0].ruleId").value("TITLE_AND_OBJECTIVES"))
                .andExpect(jsonPath("$.data.glossary.length()").value(4));

        mockMvc.perform(get("/api/projects/{projectId}/versions", "proj-http-view"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].versionId").value(commit.versionId()));
    }

    private static final class NoopTaskPublisher implements TaskEventPublisher {
        @Override
        public String createTask(String projectId, TaskType type, String initMessage) {
            return "task-http";
        }

        @Override
        public void updateProgress(String taskId, TaskStatus status, int progress, String message, Object payload) {
        }
    }
}
