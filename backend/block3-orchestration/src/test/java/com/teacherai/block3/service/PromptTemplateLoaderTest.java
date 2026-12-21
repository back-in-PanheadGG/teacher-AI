package com.teacherai.block3.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PromptTemplateLoaderTest {

    @Test
    void allRequiredPromptsAreExternalizedUnderResources() {
        PromptTemplateLoader loader = new PromptTemplateLoader();

        assertThat(loader.load(PromptTemplateLoader.INTENT_EXTRACT))
                .contains("增量合并", "不要自行补全");
        assertThat(loader.load(PromptTemplateLoader.INTENT_SCHEMA)).contains("IntentSnapshotDTO");
        assertThat(loader.load(PromptTemplateLoader.HISTORY_SUMMARY)).contains("历史摘要", "不要编造");
        assertThat(loader.load(PromptTemplateLoader.LESSON_GENERATE))
                .contains("教学编排规则", "citedChunkIds", "禁止编造");
        assertThat(loader.load(PromptTemplateLoader.LESSON_REPAIR))
                .contains("validationErrors", "定向修复", "citedChunkIds");
        assertThat(loader.load(PromptTemplateLoader.LESSON_SCHEMA)).contains("LessonCandidateDTO");
        assertThat(loader.load(PromptTemplateLoader.LESSON_GENERATE)).doesNotContain("frozenIntent");
        assertThat(loader.load(PromptTemplateLoader.LESSON_REPAIR)).doesNotContain("frozenIntent");
        assertThat(loader.load(PromptTemplateLoader.LESSON_SCHEMA)).doesNotContain("frozenIntent");
        assertThat(loader.load(PromptTemplateLoader.INTENT_EXTRACT)).doesNotContain("intent_schema.txt");
        assertThat(loader.load(PromptTemplateLoader.LESSON_GENERATE)).doesNotContain("lesson_schema.txt");
        assertThat(loader.load(PromptTemplateLoader.LESSON_REPAIR)).doesNotContain("lesson_schema.txt");
    }
}
