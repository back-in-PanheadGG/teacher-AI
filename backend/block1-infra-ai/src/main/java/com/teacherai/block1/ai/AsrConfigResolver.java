package com.teacherai.block1.ai;

import java.net.URI;
import java.util.Locale;

/**
 * 统一的 ASR 语音转写配置判定器：
 * 确保 {@link AudioTranscribeService#getCapability()} 与 {@link OpenAiCompatibleModelAdapterClient#transcribeAudio(String)}
 * 使用完全一致的可用性判断规则，防止“能力查询宣称可用、实际调用却因缺 Key 被拒”的不一致问题。
 */
final class AsrConfigResolver {

    private AsrConfigResolver() {
    }

    record ResolvedAsrConfig(
            boolean configured,
            boolean available,
            String state,
            String provider,
            String model,
            String baseUrl,
            String apiKey,
            String statusMessage) {
    }

    static ResolvedAsrConfig resolve(AiProperties aiProperties) {
        String defaultModel = aiProperties == null || aiProperties.getAsrModel() == null
                ? "whisper-1" : aiProperties.getAsrModel();
        if (aiProperties != null && aiProperties.isMock()) {
            return new ResolvedAsrConfig(true, true, "mock", "mock-asr", defaultModel,
                    "", "", "当前处于开发 Mock 语音转写模式");
        }
        AiProperties.AsrProperties asr = aiProperties == null ? null : aiProperties.getAsr();
        String provider = asr == null || asr.getProvider() == null
                ? "auto" : asr.getProvider().trim().toLowerCase(Locale.ROOT);
        String model = (asr != null && asr.getModel() != null && !asr.getModel().isBlank())
                ? asr.getModel().trim() : defaultModel;
        String baseUrl = (asr == null || asr.getBaseUrl() == null) ? "" : asr.getBaseUrl().trim();
        String apiKey = (asr == null || asr.getApiKey() == null) ? "" : asr.getApiKey().trim();

        if ("disabled".equals(provider) || "none".equals(provider)) {
            return new ResolvedAsrConfig(false, false, "disabled", "disabled", model,
                    baseUrl, "", "云端 ASR 语音转写服务已禁用（ASR_PROVIDER=disabled），前端可使用浏览器语音识别或手动文字输入");
        }
        if (baseUrl.isBlank()) {
            return new ResolvedAsrConfig(false, false, "unconfigured", "unconfigured", model,
                    "", "", "未配置独立 ASR 语音转写端点（需配置 ASR_BASE_URL；非本地服务需同时配置独立 ASR_API_KEY），前端可使用浏览器语音识别或手动文字输入");
        }
        boolean local = isLocalEndpoint(baseUrl);
        if (!local && apiKey.isBlank()) {
            return new ResolvedAsrConfig(false, false, "unconfigured", "unconfigured", model,
                    baseUrl, "", "非本地 ASR 服务缺少独立密钥（ASR_API_KEY），当前不可用；请补充 ASR_API_KEY 或改用文字输入");
        }
        String msg = local && apiKey.isBlank()
                ? "本地免密 ASR 语音转写服务已配置"
                : "独立云端语音转写服务已配置";
        return new ResolvedAsrConfig(true, true, "configured", "openai-compatible", model,
                baseUrl, apiKey, msg);
    }

    static boolean isLocalEndpoint(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return false;
        }
        try {
            String host = URI.create(baseUrl.trim()).getHost();
            return "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "::1".equals(host);
        } catch (Exception ex) {
            return false;
        }
    }
}
