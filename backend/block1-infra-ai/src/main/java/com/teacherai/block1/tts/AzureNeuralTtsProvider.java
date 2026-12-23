package com.teacherai.block1.tts;

import com.teacherai.contract.tts.TtsCapabilityDTO;
import com.teacherai.contract.tts.TtsProvider;
import com.teacherai.contract.tts.TtsRequest;
import com.teacherai.contract.tts.TtsSynthesisResult;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.util.List;

@Component
public class AzureNeuralTtsProvider implements TtsProvider {
    private final TtsProperties properties;
    private final RestClient client;

    public AzureNeuralTtsProvider(TtsProperties properties) {
        this.properties = properties;
        this.client = TtsAudio.client(properties);
    }

    @Override
    public String providerId() {
        return "azure";
    }

    @Override
    public boolean isConfigured() {
        return StringUtils.hasText(properties.getAzureRegion()) && StringUtils.hasText(properties.getAzureKey());
    }

    @Override
    public TtsCapabilityDTO capability() {
        return new TtsCapabilityDTO(isConfigured(), providerId(), properties.getVoice(),
                List.of("zh-CN-XiaoxiaoNeural", "zh-CN-YunxiNeural", "zh-CN-XiaoyiNeural",
                        "zh-CN-YunjianNeural"), true, isConfigured() ? "Azure 语音合成已配置" : "未配置 Azure 区域或密钥");
    }

    @Override
    public TtsSynthesisResult synthesize(TtsRequest request) {
        if (!isConfigured() || !properties.getAzureRegion().matches("[a-zA-Z0-9-]+")) {
            throw TtsAudio.unavailable();
        }
        String voice = request.normalizedVoice(properties.getVoice());
        String ssml = "<speak version='1.0' xml:lang='zh-CN'><voice name='" + escape(voice)
                + "'><prosody rate='" + request.normalizedSpeed() + "'>" + escape(request.text())
                + "</prosody></voice></speak>";
        try {
            byte[] bytes = client.post()
                    .uri("https://{region}.tts.speech.microsoft.com/cognitiveservices/v1", properties.getAzureRegion())
                    .header("Ocp-Apim-Subscription-Key", properties.getAzureKey())
                    .header("X-Microsoft-OutputFormat", "audio-24khz-48kbitrate-mono-mp3")
                    .contentType(MediaType.parseMediaType("application/ssml+xml"))
                    .body(ssml.getBytes(StandardCharsets.UTF_8))
                    .retrieve().body(byte[].class);
            return TtsAudio.result(bytes, providerId(), request, voice, "mp3", null, false);
        } catch (RuntimeException ex) {
            throw TtsAudio.unavailable();
        }
    }

    private static String escape(String input) {
        return input.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("'", "&apos;").replace("\"", "&quot;");
    }
}
