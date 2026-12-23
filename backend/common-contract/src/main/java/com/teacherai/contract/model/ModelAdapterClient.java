package com.teacherai.contract.model;

import java.util.List;

/**
 * 统一云端大模型与语音/多模态适配接口（由 block1-infra-ai 实现，供区块 2/3/4 调用）。
 */
public interface ModelAdapterClient {

    /**
     * 通用文本多轮对话。
     */
    String chat(ChatRequest req);

    /**
     * 约束返回结构化 JSON 并自动反序列化为指定 DTO。
     */
    <T> T generateStructured(StructuredPrompt req, Class<T> targetType);

    /**
     * 批量文本向量化，返回等长浮点向量列表。
     */
    List<float[]> embed(List<String> texts);

    /**
     * 音频转文字（带时间戳片段）。
     */
    TranscriptResultDTO transcribeAudio(String localFilePath);

    /**
     * 视频/图片关键帧多模态内容理解。
     */
    List<FrameSummaryDTO> analyzeKeyframes(String localMediaPath);

    /** 默认将完整的非空回复一次性传给回调。 */
    default String streamChat(ChatRequest request, java.util.function.Consumer<String> onDelta) {
        String full = chat(request);
        if (full != null && !full.isEmpty() && onDelta != null) {
            onDelta.accept(full);
        }
        return full;
    }
}
