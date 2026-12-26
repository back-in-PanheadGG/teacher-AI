package com.teacherai.block1.ai;

import com.sun.net.httpserver.HttpServer;
import com.teacherai.block1.system.InfraProperties;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.model.ChatMessageInput;
import com.teacherai.contract.model.ChatRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class AiRuntimeConfigServiceTest {

    private final ObjectMapper objectMapper = JsonMapper.builder().build();

    @Test
    void enforcesDeepSeekOfficialAndOpenAiOnlyWithMaskingAndPersistence(@TempDir Path tempDir) {
        AiProperties aiProps = new AiProperties();
        aiProps.setMock(false);
        aiProps.setBaseUrl("https://api.deepseek.com/v1");
        aiProps.setChatModel("deepseek-chat");
        aiProps.setApiKey("sk-initial-env-key-1234");

        InfraProperties infraProps = new InfraProperties();
        infraProps.setStorageRoot(tempDir.toString());

        AiRuntimeConfigService service = new AiRuntimeConfigService(aiProps, infraProps, objectMapper);
        service.loadPersistedIfPresent();

        // Initial view masks key & lists strictly DeepSeek + OpenAI
        var initial = service.getConfig();
        assertThat(initial.provider()).isEqualTo("deepseek");
        assertThat(initial.hasApiKey()).isTrue();
        assertThat(initial.maskedApiKey()).doesNotContain("initial-env-key").endsWith("1234");
        assertThat(initial.supportedProviders()).extracting(AiRuntimeConfigService.ProviderMetadata::id)
                .containsExactly("deepseek", "openai");

        // Unsupported provider rejected
        assertThatThrownBy(() -> service.updateConfig(
                new AiRuntimeConfigService.UpdateAiConfigRequest("anthropic", "https://api.anthropic.com/v1", "sk-test-9999", "claude", false),
                "teacher-1"))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // DeepSeek official rejects non-official host
        assertThatThrownBy(() -> service.updateConfig(
                new AiRuntimeConfigService.UpdateAiConfigRequest("deepseek", "https://proxy.evil.example/v1", "sk-test-9999", "deepseek-chat", false),
                "teacher-1"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("DeepSeek 官方");

        // DeepSeek official normalizes bare host to /v1 and preserves key when omitted
        var updatedDeepSeek = service.updateConfig(
                new AiRuntimeConfigService.UpdateAiConfigRequest("deepseek", "https://api.deepseek.com", "", "deepseek-reasoner", false),
                "teacher-1");
        assertThat(updatedDeepSeek.baseUrl()).isEqualTo("https://api.deepseek.com/v1");
        assertThat(updatedDeepSeek.chatModel()).isEqualTo("deepseek-reasoner");
        assertThat(updatedDeepSeek.hasApiKey()).isTrue();
        assertThat(updatedDeepSeek.maskedApiKey()).endsWith("1234");

        // Switch to OpenAI with new key and custom compatible URL
        var updatedOpenAi = service.updateConfig(
                new AiRuntimeConfigService.UpdateAiConfigRequest("openai", "https://api.openai.com/v1/chat/completions", "sk-openai-live-abcd9999", "gpt-4o-mini", false),
                "teacher-2");
        assertThat(updatedOpenAi.provider()).isEqualTo("openai");
        assertThat(updatedOpenAi.baseUrl()).isEqualTo("https://api.openai.com/v1");
        assertThat(updatedOpenAi.chatModel()).isEqualTo("gpt-4o-mini");
        assertThat(updatedOpenAi.maskedApiKey()).endsWith("9999").doesNotContain("abcd");
        assertThat(aiProps.getApiKey()).isEqualTo("sk-openai-live-abcd9999");

        // Reload in a brand-new instance from disk -> persists cleanly
        AiProperties freshAiProps = new AiProperties();
        freshAiProps.setMock(false);
        AiRuntimeConfigService reloadedService = new AiRuntimeConfigService(freshAiProps, infraProps, objectMapper);
        reloadedService.loadPersistedIfPresent();
        var reloaded = reloadedService.getConfig();
        assertThat(reloaded.provider()).isEqualTo("openai");
        assertThat(reloaded.chatModel()).isEqualTo("gpt-4o-mini");
        assertThat(reloaded.maskedApiKey()).endsWith("9999");
        assertThat(freshAiProps.getApiKey()).isEqualTo("sk-openai-live-abcd9999");

        // Explicit clearApiKey removes key
        var cleared = reloadedService.updateConfig(
                new AiRuntimeConfigService.UpdateAiConfigRequest("openai", "https://api.openai.com/v1", null, "gpt-4o-mini", true),
                "teacher-2");
        assertThat(cleared.hasApiKey()).isFalse();
        assertThat(cleared.maskedApiKey()).isEmpty();
    }

    @Test
    void testConnectionAndHotReloadSwitchAdapterEndpointWithoutRestart(@TempDir Path tempDir) throws Exception {
        AtomicReference<String> receivedAuth = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            receivedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            String auth = receivedAuth.get();
            int status = "Bearer sk-valid-openai-key-7777".equals(auth) ? 200 : 401;
            byte[] body = (status == 200
                    ? "{\"choices\":[{\"message\":{\"content\":\"pong\"}}],\"usage\":{\"prompt_tokens\":3}}"
                    : "{\"error\":{\"message\":\"invalid key\"}}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        try {
            String mockBaseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            AiProperties aiProps = new AiProperties();
            aiProps.setMock(false);
            aiProps.setBaseUrl("http://127.0.0.1:1/v1");
            aiProps.setApiKey("sk-old-unused-key-0000");
            aiProps.setChatModel("deepseek-chat");
            aiProps.setMaxRetries(0);

            InfraProperties infraProps = new InfraProperties();
            infraProps.setStorageRoot(tempDir.toString());

            AiRuntimeConfigService configService = new AiRuntimeConfigService(aiProps, infraProps, objectMapper);
            OpenAiCompatibleModelAdapterClient adapter = new OpenAiCompatibleModelAdapterClient(
                    aiProps, mock(ModelLogService.class), objectMapper);

            // 1. Test connection with invalid key -> 401 diagnostic
            var failRes = configService.testConnection(new AiRuntimeConfigService.TestAiConfigRequest(
                    "openai", mockBaseUrl, "sk-wrong-key-1111", "gpt-4o-mini"));
            assertThat(failRes.ok()).isFalse();
            assertThat(failRes.httpStatus()).isEqualTo(401);

            // 2. Test connection with valid key -> 200 ok
            var okRes = configService.testConnection(new AiRuntimeConfigService.TestAiConfigRequest(
                    "openai", mockBaseUrl, "sk-valid-openai-key-7777", "gpt-4o-mini"));
            assertThat(okRes.ok()).isTrue();
            assertThat(okRes.httpStatus()).isEqualTo(200);

            // 3. Hot-update config -> existing OpenAiCompatibleModelAdapterClient switches baseUrl & key live!
            configService.updateConfig(new AiRuntimeConfigService.UpdateAiConfigRequest(
                    "openai", mockBaseUrl, "sk-valid-openai-key-7777", "gpt-4o-mini", false), "teacher-1");

            String reply = adapter.chat(ChatRequest.of("proj-1", "TEST", "sys",
                    List.of(new ChatMessageInput("user", "hi"))));
            assertThat(reply).isEqualTo("pong");
            assertThat(receivedAuth.get()).isEqualTo("Bearer sk-valid-openai-key-7777");
        } finally {
            server.stop(0);
        }
    }
}
