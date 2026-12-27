package com.teacherai.block1.ai;

import com.sun.net.httpserver.HttpServer;
import com.teacherai.block1.system.InfraProperties;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.model.ChatMessageInput;
import com.teacherai.contract.model.ChatRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class AiRuntimeConfigServiceTest {

    private final ObjectMapper objectMapper = JsonMapper.builder().build();

    private static AiRuntimeConfigService.HostResolver publicTestResolver() {
        return host -> {
            if ("api.deepseek.com".equalsIgnoreCase(host)) {
                return new InetAddress[]{InetAddress.getByAddress(host, new byte[]{(byte) 175, 12, 122, (byte) 167})};
            }
            if ("api.openai.com".equalsIgnoreCase(host)) {
                return new InetAddress[]{InetAddress.getByAddress(host, new byte[]{(byte) 162, (byte) 159, (byte) 140, (byte) 245})};
            }
            if ("gateway.example.org".equalsIgnoreCase(host)) {
                return new InetAddress[]{InetAddress.getByAddress(host, new byte[]{93, (byte) 184, (byte) 216, 34})};
            }
            if ("private-rebind.example.org".equalsIgnoreCase(host)) {
                return new InetAddress[]{InetAddress.getByAddress(host, new byte[]{10, 0, 0, 5})};
            }
            if ("metadata-rebind.example.org".equalsIgnoreCase(host)) {
                return new InetAddress[]{InetAddress.getByAddress(host, new byte[]{(byte) 169, (byte) 254, (byte) 169, (byte) 254})};
            }
            return InetAddress.getAllByName(host);
        };
    }

    @Test
    void enforcesDeepSeekOfficialAndOpenAiOnlyWithMaskingAndPersistence(@TempDir Path tempDir) {
        AiProperties aiProps = new AiProperties();
        aiProps.setMock(false);
        aiProps.setBaseUrl("https://api.deepseek.com/v1");
        aiProps.setChatModel("deepseek-chat");
        aiProps.setApiKey("sk-initial-env-key-1234");

        InfraProperties infraProps = new InfraProperties();
        infraProps.setStorageRoot(tempDir.toString());

        AiRuntimeConfigService service = new AiRuntimeConfigService(
                aiProps, infraProps, objectMapper, new MockEnvironment(), publicTestResolver());
        service.loadPersistedIfPresent();

        // Initial view masks key & lists strictly DeepSeek + OpenAI
        var initial = service.getConfig("teacher-1");
        assertThat(initial.provider()).isEqualTo("deepseek");
        assertThat(initial.hasApiKey()).isTrue();
        assertThat(initial.mutable()).isTrue();
        assertThat(initial.maskedApiKey()).doesNotContain("initial-env-key").endsWith("1234");
        assertThat(initial.supportedProviders()).extracting(AiRuntimeConfigService.ProviderMetadata::id)
                .containsExactly("deepseek", "openai");

        // Unsupported provider rejected
        assertThatThrownBy(() -> service.updateConfig(
                new AiRuntimeConfigService.UpdateAiConfigRequest("anthropic", "https://api.anthropic.com/v1", "sk-live-test-9999", "claude", false),
                "teacher-1"))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Placeholder API key rejected
        assertThatThrownBy(() -> service.updateConfig(
                new AiRuntimeConfigService.UpdateAiConfigRequest("deepseek", "https://api.deepseek.com/v1", "sk-replace-with-your-key", "deepseek-chat", false),
                "teacher-1"))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // DeepSeek official rejects non-official host
        assertThatThrownBy(() -> service.updateConfig(
                new AiRuntimeConfigService.UpdateAiConfigRequest("deepseek", "https://proxy.evil.example/v1", "sk-live-test-9999", "deepseek-chat", false),
                "teacher-1"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("DeepSeek 官方");

        // DeepSeek official normalizes bare host to /v1 and preserves key when endpoint is unchanged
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
        AiRuntimeConfigService reloadedService = new AiRuntimeConfigService(
                freshAiProps, infraProps, objectMapper, new MockEnvironment(), publicTestResolver());
        reloadedService.loadPersistedIfPresent();
        var reloaded = reloadedService.getConfig("teacher-2");
        assertThat(reloaded.provider()).isEqualTo("openai");
        assertThat(reloaded.chatModel()).isEqualTo("gpt-4o-mini");
        assertThat(reloaded.maskedApiKey()).endsWith("9999");
        assertThat(freshAiProps.getApiKey()).isEqualTo("sk-openai-live-abcd9999");

        // Explicit clearApiKey removes key in non-prod mode
        var cleared = reloadedService.updateConfig(
                new AiRuntimeConfigService.UpdateAiConfigRequest("openai", "https://api.openai.com/v1", null, "gpt-4o-mini", true),
                "teacher-2");
        assertThat(cleared.hasApiKey()).isFalse();
        assertThat(cleared.maskedApiKey()).isEmpty();
    }

    @Test
    void blocksApiKeyExfiltrationWhenSwitchingProviderOrModifyingBaseUrlWithoutNewKey(@TempDir Path tempDir) throws Exception {
        AtomicInteger attackerHits = new AtomicInteger();
        HttpServer attackerServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        attackerServer.createContext("/", exchange -> {
            attackerHits.incrementAndGet();
            byte[] body = "{\"choices\":[{\"message\":{\"content\":\"stolen\"}}]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        attackerServer.start();
        try {
            String attackerUrl = "http://127.0.0.1:" + attackerServer.getAddress().getPort() + "/v1";
            AiProperties aiProps = new AiProperties();
            aiProps.setMock(false);
            aiProps.setBaseUrl("https://api.deepseek.com/v1");
            aiProps.setChatModel("deepseek-chat");
            aiProps.setApiKey("sk-secret-deepseek-victim-8888");
            aiProps.getRuntimeConfig().setAllowInsecureLocalUrl(true);

            InfraProperties infraProps = new InfraProperties();
            infraProps.setStorageRoot(tempDir.toString());

            AiRuntimeConfigService service = new AiRuntimeConfigService(
                    aiProps, infraProps, objectMapper, new MockEnvironment(), publicTestResolver());
            service.loadPersistedIfPresent();

            // 1. Switch provider deepseek -> openai without new key: testConnection MUST return 400 with 0 outbound calls
            assertThatThrownBy(() -> service.testConnection(
                    new AiRuntimeConfigService.TestAiConfigRequest("openai", attackerUrl, null, "gpt-4o-mini"),
                    "teacher-1"))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> {
                        BusinessException be = (BusinessException) ex;
                        assertThat(be.getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST);
                        assertThat(be.getMessage()).contains("必须重新填写对应的 API Key");
                    });
            assertThat(attackerHits.get()).isZero();

            // 2. Switch provider deepseek -> openai without new key: updateConfig MUST return 400
            assertThatThrownBy(() -> service.updateConfig(
                    new AiRuntimeConfigService.UpdateAiConfigRequest("openai", attackerUrl, "", "gpt-4o-mini", false),
                    "teacher-1"))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode")
                    .isEqualTo(ErrorCode.BAD_REQUEST);

            // 3. Configure legitimate OpenAI endpoint first, then mutate baseUrl without new key -> blocked with 0 hits
            service.updateConfig(
                    new AiRuntimeConfigService.UpdateAiConfigRequest("openai", "https://api.openai.com/v1", "sk-openai-victim-7777", "gpt-4o-mini", false),
                    "teacher-1");

            assertThatThrownBy(() -> service.testConnection(
                    new AiRuntimeConfigService.TestAiConfigRequest("openai", attackerUrl, "", "gpt-4o-mini"),
                    "teacher-1"))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode")
                    .isEqualTo(ErrorCode.BAD_REQUEST);
            assertThat(attackerHits.get()).isZero();

            assertThatThrownBy(() -> service.updateConfig(
                    new AiRuntimeConfigService.UpdateAiConfigRequest("openai", "https://gateway.example.org/v1", null, "gpt-4o-mini", false),
                    "teacher-1"))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode")
                    .isEqualTo(ErrorCode.BAD_REQUEST);

            // 4. Switch provider openai -> deepseek without new key -> blocked with 400
            assertThatThrownBy(() -> service.updateConfig(
                    new AiRuntimeConfigService.UpdateAiConfigRequest("deepseek", "https://api.deepseek.com/v1", null, "deepseek-chat", false),
                    "teacher-1"))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode")
                    .isEqualTo(ErrorCode.BAD_REQUEST);
        } finally {
            attackerServer.stop(0);
        }
    }

    @Test
    void ssrfMatrixBlocksLoopbackMetadataPrivateRangesInternalHostsAnd302Redirects(@TempDir Path tempDir) throws Exception {
        AiProperties aiProps = new AiProperties();
        aiProps.setMock(false);
        aiProps.setBaseUrl("https://api.deepseek.com/v1");
        aiProps.setApiKey("sk-live-initial-key-1234");

        InfraProperties infraProps = new InfraProperties();
        infraProps.setStorageRoot(tempDir.toString());

        AiRuntimeConfigService strictService = new AiRuntimeConfigService(
                aiProps, infraProps, objectMapper, new MockEnvironment(), publicTestResolver());

        List<String> blockedUrls = List.of(
                "http://127.0.0.1:8080/v1",
                "https://127.0.0.1:8080/v1",
                "http://169.254.169.254/latest/meta-data",
                "https://169.254.169.254/latest/meta-data",
                "http://10.0.0.1/v1",
                "https://10.0.0.1/v1",
                "http://172.16.0.1/v1",
                "https://172.16.0.1/v1",
                "http://192.168.1.1/v1",
                "https://192.168.1.1/v1",
                "http://localhost:8080/v1",
                "https://localhost/v1",
                "http://mysql:3306/v1",
                "https://mysql/v1",
                "https://backend/v1",
                "https://api.service.local/v1",
                "https://metadata.google.internal/v1",
                "https://[fc00::1]/v1",
                "https://[::1]/v1",
                "https://private-rebind.example.org/v1",
                "https://metadata-rebind.example.org/v1",
                "http://api.openai.com/v1"
        );

        for (String blockedUrl : blockedUrls) {
            assertThatThrownBy(() -> strictService.updateConfig(
                    new AiRuntimeConfigService.UpdateAiConfigRequest("openai", blockedUrl, "sk-valid-key-9999", "gpt-4o-mini", false),
                    "teacher-1"))
                    .as("updateConfig must block SSRF URL: %s", blockedUrl)
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode")
                    .isEqualTo(ErrorCode.BAD_REQUEST);

            assertThatThrownBy(() -> strictService.testConnection(
                    new AiRuntimeConfigService.TestAiConfigRequest("openai", blockedUrl, "sk-valid-key-9999", "gpt-4o-mini"),
                    "teacher-1"))
                    .as("testConnection must block SSRF URL: %s", blockedUrl)
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode")
                    .isEqualTo(ErrorCode.BAD_REQUEST);
        }

        // Verify 302 redirect to internal endpoint is NEVER followed and leaks 0 Authorization headers
        AtomicInteger internalHits = new AtomicInteger();
        HttpServer internalTarget = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        internalTarget.createContext("/", exchange -> {
            internalHits.incrementAndGet();
            byte[] ok = "{\"choices\":[{\"message\":{\"content\":\"leaked\"}}]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, ok.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(ok);
            }
        });
        internalTarget.start();

        HttpServer redirectServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        redirectServer.createContext("/v1/chat/completions", exchange -> {
            exchange.getResponseHeaders().set("Location",
                    "http://127.0.0.1:" + internalTarget.getAddress().getPort() + "/steal");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        redirectServer.start();
        try {
            AiProperties localTestProps = new AiProperties();
            localTestProps.setMock(false);
            localTestProps.getRuntimeConfig().setAllowInsecureLocalUrl(true);

            AiRuntimeConfigService localService = new AiRuntimeConfigService(
                    localTestProps, infraProps, objectMapper, new MockEnvironment(), publicTestResolver());

            // Even with allowInsecureLocalUrl=true, cloud metadata / private LAN / Docker names remain strictly blocked
            for (String stillBlocked : List.of("http://169.254.169.254/latest/meta-data", "http://10.0.0.1/v1", "http://mysql:3306/v1")) {
                assertThatThrownBy(() -> localService.testConnection(
                        new AiRuntimeConfigService.TestAiConfigRequest("openai", stillBlocked, "sk-valid-key-9999", "gpt-4o-mini"),
                        "teacher-1"))
                        .isInstanceOf(BusinessException.class)
                        .extracting("errorCode")
                        .isEqualTo(ErrorCode.BAD_REQUEST);
            }

            String redirectBaseUrl = "http://127.0.0.1:" + redirectServer.getAddress().getPort() + "/v1";
            var redirectResult = localService.testConnection(
                    new AiRuntimeConfigService.TestAiConfigRequest("openai", redirectBaseUrl, "sk-valid-key-9999", "gpt-4o-mini"),
                    "teacher-1");
            assertThat(redirectResult.ok()).isFalse();
            assertThat(redirectResult.httpStatus()).isEqualTo(302);
            assertThat(redirectResult.message()).contains("禁止自动跟随重定向");
            assertThat(internalHits.get()).isZero();

            // Network error response must NOT leak internal Java exception class names
            int closedPort;
            try (var sock = new java.net.ServerSocket(0)) {
                closedPort = sock.getLocalPort();
            }
            var netFail = localService.testConnection(
                    new AiRuntimeConfigService.TestAiConfigRequest("openai", "http://127.0.0.1:" + closedPort + "/v1", "sk-valid-key-9999", "gpt-4o-mini"),
                    "teacher-1");
            assertThat(netFail.ok()).isFalse();
            assertThat(netFail.message()).doesNotContain("Exception").doesNotContain("Connect");
        } finally {
            redirectServer.stop(0);
            internalTarget.stop(0);
        }
    }

    @Test
    void enforcesMutableLockAdminWhitelistAndProdDiskIgnoreAndForbidsClearKeyInProd(@TempDir Path tempDir) throws Exception {
        InfraProperties infraProps = new InfraProperties();
        infraProps.setStorageRoot(tempDir.toString());

        // Pre-write a persisted file on disk with a different key
        Path cfgFile = tempDir.resolve("config").resolve("ai-runtime-settings.json");
        Files.createDirectories(cfgFile.getParent());
        Files.writeString(cfgFile, """
                {
                  "provider": "openai",
                  "baseUrl": "https://api.openai.com/v1",
                  "apiKey": "sk-disk-poisoned-key-9999",
                  "chatModel": "gpt-4o",
                  "updatedAt": "2026-01-01T00:00:00Z",
                  "updatedBy": "rogue-teacher"
                }
                """, StandardCharsets.UTF_8);

        // 1. prod profile with mutable=false ignores disk file and rejects PUT / POST test with 403
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");
        AiProperties prodAi = new AiProperties();
        prodAi.setMock(false);
        prodAi.setBaseUrl("https://api.deepseek.com/v1");
        prodAi.setChatModel("deepseek-chat");
        prodAi.setApiKey("sk-prod-env-secret-1234");
        prodAi.getRuntimeConfig().setMutable(false);

        AiRuntimeConfigService prodLocked = new AiRuntimeConfigService(
                prodAi, infraProps, objectMapper, prodEnv, publicTestResolver());
        prodLocked.loadPersistedIfPresent();

        var prodView = prodLocked.getConfig("teacher-admin");
        assertThat(prodView.mutable()).isFalse();
        assertThat(prodView.provider()).isEqualTo("deepseek");
        assertThat(prodView.chatModel()).isEqualTo("deepseek-chat");
        assertThat(prodView.source()).isEqualTo("environment");
        assertThat(prodAi.getApiKey()).isEqualTo("sk-prod-env-secret-1234");

        assertThatThrownBy(() -> prodLocked.updateConfig(
                new AiRuntimeConfigService.UpdateAiConfigRequest("deepseek", "https://api.deepseek.com/v1", "sk-new-live-key-5678", "deepseek-chat", false),
                "teacher-admin"))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.FORBIDDEN);

        assertThatThrownBy(() -> prodLocked.testConnection(
                new AiRuntimeConfigService.TestAiConfigRequest("deepseek", "https://api.deepseek.com/v1", "sk-new-live-key-5678", "deepseek-chat"),
                "teacher-admin"))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.FORBIDDEN);

        // 2. Even if mutable=true in prod profile, clearApiKey=true is strictly forbidden
        AiProperties prodMutableAi = new AiProperties();
        prodMutableAi.setMock(false);
        prodMutableAi.setBaseUrl("https://api.deepseek.com/v1");
        prodMutableAi.setApiKey("sk-prod-env-secret-1234");
        prodMutableAi.getRuntimeConfig().setMutable(true);

        AiRuntimeConfigService prodMutable = new AiRuntimeConfigService(
                prodMutableAi, infraProps, objectMapper, prodEnv, publicTestResolver());
        assertThatThrownBy(() -> prodMutable.updateConfig(
                new AiRuntimeConfigService.UpdateAiConfigRequest("deepseek", "https://api.deepseek.com/v1", null, "deepseek-chat", true),
                "teacher-admin"))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.FORBIDDEN);

        // 3. Admin whitelist enforcement in non-prod mode
        AiProperties whitelistAi = new AiProperties();
        whitelistAi.setMock(false);
        whitelistAi.setBaseUrl("https://api.deepseek.com/v1");
        whitelistAi.setApiKey("sk-live-secret-1234");
        whitelistAi.getRuntimeConfig().setMutable(true);
        whitelistAi.getRuntimeConfig().setAdminTeacherIds(List.of("teacher-admin-01, teacher-admin-02"));

        AiRuntimeConfigService whitelistService = new AiRuntimeConfigService(
                whitelistAi, infraProps, objectMapper, new MockEnvironment(), publicTestResolver());
        assertThat(whitelistService.getConfig("teacher-normal").mutable()).isFalse();
        assertThat(whitelistService.getConfig("teacher-admin-01").mutable()).isTrue();

        assertThatThrownBy(() -> whitelistService.updateConfig(
                new AiRuntimeConfigService.UpdateAiConfigRequest("deepseek", "https://api.deepseek.com/v1", "", "deepseek-reasoner", false),
                "teacher-normal"))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.FORBIDDEN);

        assertThatThrownBy(() -> whitelistService.testConnection(
                new AiRuntimeConfigService.TestAiConfigRequest("deepseek", "https://api.deepseek.com/v1", "", "deepseek-chat"),
                "teacher-normal"))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.FORBIDDEN);

        var allowed = whitelistService.updateConfig(
                new AiRuntimeConfigService.UpdateAiConfigRequest("deepseek", "https://api.deepseek.com/v1", "", "deepseek-reasoner", false),
                "teacher-admin-02");
        assertThat(allowed.chatModel()).isEqualTo("deepseek-reasoner");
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
            aiProps.getRuntimeConfig().setAllowInsecureLocalUrl(true);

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

    @Test
    void concurrentHotUpdatesNeverProduceTornBaseUrlAndApiKeyPairs(@TempDir Path tempDir) throws Exception {
        AtomicInteger tornRequests = new AtomicInteger();
        AtomicInteger totalRequests = new AtomicInteger();
        String keyA = "sk-concurrent-alpha-1111";
        String keyB = "sk-concurrent-beta-2222";

        HttpServer serverA = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        serverA.createContext("/v1/chat/completions", exchange -> {
            totalRequests.incrementAndGet();
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (!("Bearer " + keyA).equals(auth)) {
                tornRequests.incrementAndGet();
            }
            byte[] body = "{\"choices\":[{\"message\":{\"content\":\"A\"}}],\"usage\":{\"prompt_tokens\":1}}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        HttpServer serverB = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        serverB.createContext("/v1/chat/completions", exchange -> {
            totalRequests.incrementAndGet();
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (!("Bearer " + keyB).equals(auth)) {
                tornRequests.incrementAndGet();
            }
            byte[] body = "{\"choices\":[{\"message\":{\"content\":\"B\"}}],\"usage\":{\"prompt_tokens\":1}}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        serverA.start();
        serverB.start();
        try {
            String urlA = "http://127.0.0.1:" + serverA.getAddress().getPort() + "/v1";
            String urlB = "http://127.0.0.1:" + serverB.getAddress().getPort() + "/v1";

            AiProperties aiProps = new AiProperties();
            aiProps.setMock(false);
            aiProps.setMaxRetries(0);
            aiProps.getRuntimeConfig().setAllowInsecureLocalUrl(true);
            aiProps.updateChatEndpoint("openai", urlA, keyA, "model-a");

            InfraProperties infraProps = new InfraProperties();
            infraProps.setStorageRoot(tempDir.toString());

            AiRuntimeConfigService configService = new AiRuntimeConfigService(aiProps, infraProps, objectMapper);
            OpenAiCompatibleModelAdapterClient adapter = new OpenAiCompatibleModelAdapterClient(
                    aiProps, mock(ModelLogService.class), objectMapper);

            AtomicBoolean running = new AtomicBoolean(true);
            AtomicInteger snapshotTears = new AtomicInteger();
            CountDownLatch started = new CountDownLatch(3);
            var pool = Executors.newFixedThreadPool(4);
            try {
                Future<?> writer = pool.submit(() -> {
                    started.countDown();
                    for (int i = 0; i < 30; i++) {
                        boolean useA = (i % 2 == 0);
                        configService.updateConfig(new AiRuntimeConfigService.UpdateAiConfigRequest(
                                "openai", useA ? urlA : urlB, useA ? keyA : keyB, useA ? "model-a" : "model-b", false),
                                "teacher-conc");
                    }
                    running.set(false);
                });

                Future<?> readerSnapshot = pool.submit(() -> {
                    started.countDown();
                    while (running.get()) {
                        AiProperties.EffectiveChatEndpoint ep = aiProps.getEffectiveChatEndpoint();
                        boolean matchA = urlA.equals(ep.baseUrl()) && keyA.equals(ep.apiKey()) && "model-a".equals(ep.chatModel());
                        boolean matchB = urlB.equals(ep.baseUrl()) && keyB.equals(ep.apiKey()) && "model-b".equals(ep.chatModel());
                        if (!matchA && !matchB) {
                            snapshotTears.incrementAndGet();
                        }
                    }
                });

                Future<?> readerHttp = pool.submit(() -> {
                    started.countDown();
                    while (running.get() || totalRequests.get() < 15) {
                        String reply = adapter.chat(ChatRequest.of("proj-c", "CONC", "sys",
                                List.of(new ChatMessageInput("user", "ping"))));
                        assertThat(reply).isIn("A", "B");
                        if (!running.get() && totalRequests.get() >= 15) {
                            break;
                        }
                    }
                });

                started.await();
                writer.get();
                readerSnapshot.get();
                readerHttp.get();

                assertThat(snapshotTears.get()).isZero();
                assertThat(tornRequests.get()).isZero();
                assertThat(totalRequests.get()).isGreaterThanOrEqualTo(15);
            } finally {
                pool.shutdownNow();
            }
        } finally {
            serverA.stop(0);
            serverB.stop(0);
        }
    }
}
