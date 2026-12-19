package com.teacherai.block3.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 区块 3 Prompt 模板装载器。
 *
 * <p>所有指令与输出约束都放在 {@code classpath:/prompts/}，Java 业务方法只拼装 JSON 数据，
 * 禁止把大段 Prompt 硬编码在业务代码里。</p>
 */
@Component
@ConditionalOnProperty(name = "teacherai.mock.block3-chat", havingValue = "false", matchIfMissing = false)
public class PromptTemplateLoader {

    public static final String INTENT_EXTRACT = "intent_extract.txt";
    public static final String INTENT_SCHEMA = "intent_schema.txt";
    public static final String HISTORY_SUMMARY = "history_summary.txt";
    public static final String LESSON_GENERATE = "lesson_generate.txt";
    public static final String LESSON_REPAIR = "lesson_repair.txt";
    public static final String LESSON_SCHEMA = "lesson_schema.txt";

    private static final List<String> REQUIRED_TEMPLATES = List.of(
            INTENT_EXTRACT, INTENT_SCHEMA, HISTORY_SUMMARY,
            LESSON_GENERATE, LESSON_REPAIR, LESSON_SCHEMA
    );

    private final Map<String, String> templates = new LinkedHashMap<>();

    public PromptTemplateLoader() {
        for (String name : REQUIRED_TEMPLATES) {
            templates.put(name, readRequired(name));
        }
        templates.replaceAll((name, content) -> content.strip());
    }

    public String load(String name) {
        String content = templates.get(name);
        if (content == null) {
            throw new IllegalArgumentException("未注册的 Prompt 模板: " + name);
        }
        return content;
    }

    private String readRequired(String name) {
        ClassPathResource resource = new ClassPathResource("prompts/" + name);
        if (!resource.exists()) {
            throw new IllegalStateException("缺少必需 Prompt 模板: classpath:/prompts/" + name);
        }
        try (var input = resource.getInputStream()) {
            String content = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            if (content.isBlank()) {
                throw new IllegalStateException("Prompt 模板不能为空: " + name);
            }
            return content;
        } catch (IOException ex) {
            throw new IllegalStateException("读取 Prompt 模板失败: " + name, ex);
        }
    }
}
