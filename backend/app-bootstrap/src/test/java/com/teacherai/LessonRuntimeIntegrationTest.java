package com.teacherai;

import com.teacherai.contract.lesson.BlockType;
import com.teacherai.contract.lesson.LessonBlockDTO;
import com.teacherai.contract.lesson.LessonCandidateDTO;
import com.teacherai.contract.lesson.LessonVersionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "teacherai.mock.block2-rag=false", "teacherai.mock.block3-chat=false",
        "teacherai.mock.block4-lesson=false", "teacherai.mock.block4-code=false",
        "teacherai.mock.block5-runtime=false", "app.ai.mock=true"
})
@AutoConfigureMockMvc
class LessonRuntimeIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired LessonVersionService lessons;

    @Test
    void storesFirstVersionAndProtectsHistoryAndDownloads() throws Exception {
        var result = mvc.perform(post("/api/projects").contentType("application/json")
                        .content("{\"name\":\"版本验收\",\"subject\":\"数学\"}"))
                .andExpect(status().isOk()).andReturn();
        String project = json.readTree(result.getResponse().getContentAsByteArray()).at("/data/projectId").asString();
        var lesson = new LessonCandidateDTO("加法", List.of("完成十以内加法"), "一年级", 10, List.of(
                new LessonBlockDTO("intro", BlockType.INTRO, "导入", "数一数", null, List.of()),
                new LessonBlockDTO("add", BlockType.KNOWLEDGE, "加法", "1 + 2 = 3", null, List.of()),
                new LessonBlockDTO("summary", BlockType.SUMMARY, "总结", "回顾", null, List.of())));
        var first = lessons.commitAndRenderHtml(project, lesson, "初稿");
        assertThat(first.versionNo()).isOne();
        var next = lessons.commitAndRenderHtml(project, lesson, "第二稿");
        assertThat(next.parentVersionId()).isEqualTo(first.versionId());
        String path = "/api/versions/" + first.versionId();
        mvc.perform(get(path)).andExpect(jsonPath("$.data.versionNo").value(1));
        mvc.perform(get(path + "/preview").header("X-Teacher-Id", "another"))
                .andExpect(status().isForbidden());
        mvc.perform(post(path + "/patches").contentType("application/json").content("""
                {"baseVersionId":"%s","mode":"MANUAL","blockId":"add","instructionOrContent":"新内容"}
                """.formatted(first.versionId()))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901));
        var export = mvc.perform(post(path + "/exports").contentType("application/json")
                        .content("{\"format\":\"DOCX\"}"))
                .andExpect(jsonPath("$.data.status").value("SUCCEEDED")).andReturn();
        String link = json.readTree(export.getResponse().getContentAsByteArray()).at("/data/downloadUrl").asString();
        mvc.perform(get(link).header("X-Teacher-Id", "another")).andExpect(status().isForbidden());
        assertThat(mvc.perform(get(link)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsByteArray()).startsWith((byte) 'P', (byte) 'K');
    }

    @Test
    void pythonEndpointsAreMappedEvenWithoutAnInterpreter() throws Exception {
        mvc.perform(post("/api/code-sessions").contentType("application/json")
                .content("{\"language\":\"javascript\",\"customCode\":\"1\"}")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/code-sessions/missing/events")).andExpect(jsonPath("$.code").value(40408));
        mvc.perform(post("/api/code-sessions/missing/commands").contentType("application/json")
                .content("{\"command\":\"RUN\"}")).andExpect(jsonPath("$.code").value(40408));
        mvc.perform(delete("/api/code-sessions/missing")).andExpect(jsonPath("$.code").value(40408));
    }
}
