package com.teacherai.block3.service;

import com.teacherai.contract.chat.ChatMessageDTO;
import com.teacherai.contract.chat.IntentSnapshotDTO;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.model.ModelAdapterClient;
import com.teacherai.contract.model.StructuredPrompt;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 教学意图结构化提取：历史摘要 + 当前草稿 + 最近对话原文 + 最新发言 → 更新后的 IntentSnapshotDTO。
 */
@Service
@ConditionalOnProperty(name = "teacherai.mock.block3-chat", havingValue = "false", matchIfMissing = false)
public class IntentExtractionService {

    private final ModelAdapterClient modelAdapterClient;
    private final PromptTemplateLoader promptTemplateLoader;
    private final ObjectMapper objectMapper;

    public IntentExtractionService(ModelAdapterClient modelAdapterClient,
                                   PromptTemplateLoader promptTemplateLoader,
                                   ObjectMapper objectMapper) {
        this.modelAdapterClient = modelAdapterClient;
        this.promptTemplateLoader = promptTemplateLoader;
        this.objectMapper = objectMapper;
    }

    public IntentSnapshotDTO extract(String projectId,
                                     IntentSnapshotDTO currentDraft,
                                     String historySummary,
                                     List<ChatMessageDTO> recentConversation,
                                     String latestUserMessage,
                                     List<String> boundMaterialIds) {
        IntentSnapshotDTO normalizedDraft = IntentRules.withMissingFields(currentDraft);

        List<Map<String, String>> conversation = new ArrayList<>();
        if (recentConversation != null) {
            for (ChatMessageDTO message : recentConversation) {
                Map<String, String> item = new LinkedHashMap<>();
                item.put("role", message.role());
                item.put("content", message.content());
                conversation.add(item);
            }
        }

        Map<String, Object> input = new LinkedHashMap<>();
        input.put("historySummary", historySummary == null ? "" : historySummary);
        input.put("currentIntent", normalizedDraft);
        input.put("recentConversation", conversation);
        input.put("latestUserMessage", latestUserMessage);
        input.put("boundMaterialIds", boundMaterialIds == null ? List.of() : boundMaterialIds);

        String userJson = objectMapper.writeValueAsString(input);
        StructuredPrompt prompt = StructuredPrompt.of(
                projectId,
                "INTENT_EXTRACT",
                promptTemplateLoader.load(PromptTemplateLoader.INTENT_EXTRACT),
                userJson,
                promptTemplateLoader.load(PromptTemplateLoader.INTENT_SCHEMA)
        );
        IntentSnapshotDTO extracted = modelAdapterClient.generateStructured(prompt, IntentSnapshotDTO.class);
        if (extracted == null) {
            throw new BusinessException(ErrorCode.MODEL_CALL_FAILED, "教学意图提取返回为空");
        }
        return IntentRules.mergeExtracted(normalizedDraft, extracted, boundMaterialIds);
    }
}
