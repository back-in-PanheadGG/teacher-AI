package com.teacherai.block1.tts;

import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.tts.TtsCapabilityDTO;
import com.teacherai.contract.tts.TtsProvider;
import com.teacherai.contract.tts.TtsRequest;
import com.teacherai.contract.tts.TtsSynthesisResult;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

@Component
public class OpenAiCompatibleTtsProvider implements TtsProvider {
    private final TtsProperties properties;
    private final RestClient client;

    public OpenAiCompatibleTtsProvider(TtsProperties properties) {
        this.properties = properties;
        this.client = TtsAudio.client(properties);
    }

    @Override
    public String providerId() {
        return "openai-compatible";
    }

    @Override
    public boolean isConfigured() {
        return StringUtils.hasText(properties.getBaseUrl()) && StringUtils.hasText(properties.getApiKey());
    }

    static String resolveDefaultVoice(TtsProperties properties) {
        String voice = properties.getVoice();
        String baseUrl = properties.getBaseUrl() == null ? "" : properties.getBaseUrl().toLowerCase(Locale.ROOT);
        if (!StringUtils.hasText(voice) || (voice.endsWith("Neural") && baseUrl.contains("api.openai.com"))) {
            return "alloy";
        }
        return voice.strip();
    }

    @Override
    public TtsCapabilityDTO capability() {
        return new TtsCapabilityDTO(isConfigured(), providerId(), resolveDefaultVoice(properties),
                List.of("alloy", "nova", "shimmer", "zh-CN-XiaoxiaoNeural"), true,
                isConfigured() ? "语音合成已配置" : "未配置语音服务地址或密钥");
    }

    @Override
    public TtsSynthesisResult synthesize(TtsRequest request) {
        if (!isConfigured()) {
            throw TtsAudio.unavailable();
        }
        String format = TtsAudio.format(request, properties);
        String voice = request.normalizedVoice(resolveDefaultVoice(properties));
        byte[] bytes = TtsAudio.executeWithRetry(() -> client.post()
                .uri(properties.getBaseUrl().strip().replaceFirst("/+$", "") + "/audio/speech")
                .headers(headers -> headers.setBearerAuth(properties.getApiKey()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("model", properties.getModel(), "input", request.text(),
                        "voice", voice, "speed", request.normalizedSpeed(), "response_format", format))
                .retrieve().body(byte[].class));
        return TtsAudio.result(bytes, providerId(), request, voice, format, null, false);
    }
}

final class TtsAudio {
    private TtsAudio() {}

    static RestClient client(TtsProperties properties) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(properties.getConnectTimeoutMs());
        factory.setReadTimeout(properties.getReadTimeoutMs());
        return RestClient.builder().requestFactory(factory).build();
    }

    static byte[] executeWithRetry(Supplier<byte[]> call) {
        for (int attempt = 0; attempt <= 1; attempt++) {
            try {
                return call.get();
            } catch (HttpStatusCodeException ex) {
                int status = ex.getStatusCode().value();
                if ((status == 429 || status >= 500) && attempt == 0) {
                    sleepQuietly(400L);
                    continue;
                }
                if (status == 504) {
                    throw new BusinessException(ErrorCode.MODEL_OR_SANDBOX_TIMEOUT, "语音合成服务超时 (HTTP 504)");
                }
                if (status == 401 || status == 403) {
                    throw new BusinessException(ErrorCode.TTS_UNAVAILABLE, "语音合成服务鉴权失败 (HTTP " + status + ")");
                }
                throw new BusinessException(ErrorCode.TTS_UNAVAILABLE, "语音合成服务暂不可用 (HTTP " + status + ")");
            } catch (ResourceAccessException ex) {
                boolean timeout = ex.getCause() instanceof SocketTimeoutException
                        || (ex.getMessage() != null && ex.getMessage().toLowerCase(Locale.ROOT).contains("timed out"));
                if (attempt == 0) {
                    sleepQuietly(400L);
                    continue;
                }
                if (timeout) {
                    throw new BusinessException(ErrorCode.MODEL_OR_SANDBOX_TIMEOUT, "语音合成请求超时，请稍后重试或降级浏览器语音");
                }
                throw new BusinessException(ErrorCode.TTS_UNAVAILABLE, "语音合成服务网络不可达，已建议降级浏览器语音");
            } catch (RuntimeException ex) {
                throw unavailable();
            }
        }
        throw unavailable();
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    static String format(TtsRequest request, TtsProperties properties) {
        String format = StringUtils.hasText(request.format()) ? request.normalizedFormat()
                : properties.getFormat().strip().toLowerCase(java.util.Locale.ROOT);
        if (!format.equals("mp3") && !format.equals("wav")) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "仅支持 mp3 或 wav 格式");
        }
        return format;
    }

    static BusinessException unavailable() {
        return new BusinessException(ErrorCode.TTS_UNAVAILABLE, "语音合成不可用，请使用浏览器原生语音合成");
    }

    static boolean valid(byte[] bytes, String format) {
        if (bytes == null || bytes.length < 12) {
            return false;
        }
        if ("wav".equals(format)) {
            return bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                    && bytes[8] == 'W' && bytes[9] == 'A' && bytes[10] == 'V' && bytes[11] == 'E';
        }
        return (bytes[0] == 'I' && bytes[1] == 'D' && bytes[2] == '3')
                || (bytes[0] == (byte) 0xff && (bytes[1] & 0xe0) == 0xe0);
    }

    static TtsSynthesisResult result(byte[] bytes, String provider, TtsRequest request, String voice,
                                     String format, String key, boolean cached) {
        if (!valid(bytes, format)) {
            throw unavailable();
        }
        int characters = request.text().codePointCount(0, request.text().length());
        int duration = (int) Math.round(characters * 1000.0 / (4.5 * request.normalizedSpeed()));
        return new TtsSynthesisResult(bytes, "wav".equals(format) ? "audio/wav" : "audio/mpeg",
                provider, voice, request.normalizedSpeed(), duration, key, cached);
    }
}
