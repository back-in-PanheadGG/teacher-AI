package com.teacherai.block3.service;

import com.teacherai.block3.config.Block3Properties;
import com.teacherai.contract.chat.ChatMessageDTO;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.model.ChatMessageInput;
import com.teacherai.contract.model.ChatRequest;
import com.teacherai.contract.model.ModelAdapterClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 长对话摘要压缩：历史已超过阈值时，保留最近若干完整轮原文，把更早对话压成摘要。
 *
 * <p>触发时本次请求只是“准备摘要”，由 ChatSessionService 在意图提取成功时与消息、
 * 会话状态一起落库；如果提取失败，不推进摘要边界，确保下次仍能正确增量压缩。</p>
 */
@Service
@ConditionalOnProperty(name = "teacherai.mock.block3-chat", havingValue = "false", matchIfMissing = false)
public class HistoryCompressionService {

    private final ModelAdapterClient modelAdapterClient;
    private final PromptTemplateLoader promptTemplateLoader;
    private final Block3Properties properties;
    private final ObjectMapper objectMapper;

    public HistoryCompressionService(ModelAdapterClient modelAdapterClient,
                                     PromptTemplateLoader promptTemplateLoader,
                                     Block3Properties properties,
                                     ObjectMapper objectMapper) {
        this.modelAdapterClient = modelAdapterClient;
        this.promptTemplateLoader = promptTemplateLoader;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public PreparedHistory prepare(String projectId,
                                   String existingSummary,
                                   Long summarizedUntilMsgId,
                                   List<ChatMessageDTO> history) {
        List<ChatMessageDTO> safeHistory = history == null ? List.of() : history;
        String previousSummary = existingSummary == null ? "" : existingSummary.trim();
        int recentRounds = Math.max(1, properties.getRecentTurnCount());
        int completedRounds = safeHistory.size() / 2;
        int cutoffIndex = Math.max(0, safeHistory.size() - recentRounds * 2);

        // 本次教师发言存下后才超过阈值；此刻开始压缩，保证历史 > 10 轮后立即生效。
        boolean overThreshold = completedRounds + 1 > properties.getHistoryTurnThreshold();
        boolean shouldCompress = overThreshold && cutoffIndex > 0;

        if (!shouldCompress) {
            if (summarizedUntilMsgId == null) {
                return new PreparedHistory(previousSummary, List.copyOf(safeHistory), null, false);
            }
            int contextStart = firstIndexAfterCursor(safeHistory, summarizedUntilMsgId);
            return new PreparedHistory(
                    previousSummary, List.copyOf(safeHistory.subList(contextStart, safeHistory.size())),
                    summarizedUntilMsgId, false
            );
        }

        Long nextCursor = summarizedUntilMsgId;
        int deltaStart;
        if (nextCursor == null) {
            if (previousSummary.isBlank()) {
                deltaStart = 0;
            } else {
                // 兼容旧版本已生成 summary_text 但没有游标的会话：把旧摘要视为覆盖到本次原文窗口之前，
                // 游标直接落在 cutoff 前一条消息，下一轮再按游标增量合并，避免重复摘要。
                nextCursor = safeHistory.get(cutoffIndex - 1).msgId();
                deltaStart = cutoffIndex;
            }
        } else {
            deltaStart = firstIndexAfterCursor(safeHistory, nextCursor);
        }
        List<ChatMessageDTO> delta = deltaStart < cutoffIndex
                ? safeHistory.subList(deltaStart, cutoffIndex)
                : List.of();

        String nextSummary = previousSummary;
        if (!delta.isEmpty()) {
            nextSummary = summarize(projectId, previousSummary, delta);
            nextCursor = delta.getLast().msgId();
        }
        if (nextSummary.isBlank()) {
            throw new BusinessException(ErrorCode.MODEL_CALL_FAILED, "历史对话摘要生成结果为空");
        }

        int contextStart = nextCursor == null
                ? cutoffIndex
                : firstIndexAfterCursor(safeHistory, nextCursor);
        List<ChatMessageDTO> recentContext = List.copyOf(safeHistory.subList(contextStart, safeHistory.size()));
        return new PreparedHistory(nextSummary, recentContext, nextCursor, true);
    }

    private int firstIndexAfterCursor(List<ChatMessageDTO> history, long cursor) {
        for (int i = 0; i < history.size(); i++) {
            Long msgId = history.get(i).msgId();
            if (msgId != null && msgId > cursor) {
                return i;
            }
        }
        return history.size();
    }

    private String summarize(String projectId, String previousSummary, List<ChatMessageDTO> delta) {
        List<Map<String, String>> messages = new ArrayList<>();
        for (ChatMessageDTO message : delta) {
            Map<String, String> item = new LinkedHashMap<>();
            item.put("role", message.role());
            item.put("content", message.content());
            messages.add(item);
        }
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("previousSummary", previousSummary);
        input.put("messages", messages);

        String userJson = objectMapper.writeValueAsString(input);
        ChatRequest request = new ChatRequest(
                projectId,
                "HISTORY_SUMMARY",
                promptTemplateLoader.load(PromptTemplateLoader.HISTORY_SUMMARY),
                List.of(new ChatMessageInput("user", userJson)),
                0.2,
                800,
                null
        );
        String summary = modelAdapterClient.chat(request);
        if (summary == null || summary.isBlank()) {
            throw new BusinessException(ErrorCode.MODEL_CALL_FAILED, "历史对话摘要生成结果为空");
        }
        return summary.trim();
    }

    public record PreparedHistory(String summaryText,
                                  List<ChatMessageDTO> contextMessages,
                                  Long summarizedUntilMsgId,
                                  boolean compressed) {
    }
}
