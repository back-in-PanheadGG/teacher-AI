package com.teacherai.block1.tts;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "app.tts")
public class TtsProperties {
    private String provider = "auto";
    private String baseUrl = "";
    @Value("${app.tts.api-key:${TTS_API_KEY:}}")
    private String apiKey = "";
    private String model = "tts-1";
    private String voice = "zh-CN-XiaoxiaoNeural";
    private String format = "mp3";
    private String azureRegion = "";
    @Value("${app.tts.azure-key:${AZURE_TTS_KEY:}}")
    private String azureKey = "";
    private int connectTimeoutMs = 5000;
    private int readTimeoutMs = 30000;
    private String cacheSubdir = "tts-cache";
    private int maxCacheFiles = 500;

    public String getProvider() { return provider; }
    public void setProvider(String provider) { this.provider = provider; }

    public String getBaseUrl() { return baseUrl; }
    public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }

    public String getApiKey() { return apiKey; }
    public void setApiKey(String apiKey) { this.apiKey = apiKey; }

    public String getModel() { return model; }
    public void setModel(String model) { this.model = model; }

    public String getVoice() { return voice; }
    public void setVoice(String voice) { this.voice = voice; }

    public String getFormat() { return format; }
    public void setFormat(String format) { this.format = format; }

    public String getAzureRegion() { return azureRegion; }
    public void setAzureRegion(String azureRegion) { this.azureRegion = azureRegion; }

    public String getAzureKey() { return azureKey; }
    public void setAzureKey(String azureKey) { this.azureKey = azureKey; }

    public int getConnectTimeoutMs() { return connectTimeoutMs; }
    public void setConnectTimeoutMs(int connectTimeoutMs) { this.connectTimeoutMs = connectTimeoutMs; }

    public int getReadTimeoutMs() { return readTimeoutMs; }
    public void setReadTimeoutMs(int readTimeoutMs) { this.readTimeoutMs = readTimeoutMs; }

    public String getCacheSubdir() { return cacheSubdir; }
    public void setCacheSubdir(String cacheSubdir) { this.cacheSubdir = cacheSubdir; }

    public int getMaxCacheFiles() { return maxCacheFiles; }
    public void setMaxCacheFiles(int maxCacheFiles) { this.maxCacheFiles = maxCacheFiles; }
}
