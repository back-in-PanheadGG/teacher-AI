package com.teacherai.block1.ai;

import com.sun.net.httpserver.HttpServer;
import com.teacherai.block1.system.InfraProperties;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.model.ChatMessageInput;
import com.teacherai.contract.model.ChatRequest;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class ModelNetworkAndAsrTest {

    private final ObjectMapper mapper = JsonMapper.builder().build();

    private OpenAiCompatibleModelAdapterClient clientFor(String baseUrl, int readTimeoutMs) {
        AiProperties props = new AiProperties();
        props.setMock(false);
        props.setBaseUrl(baseUrl);
        props.setApiKey("sk-test-secret-do-not-leak-987654321");
        props.setConnectTimeoutMs(2000);
        props.setReadTimeoutMs(readTimeoutMs);
        props.setMaxRetries(0);
        return new OpenAiCompatibleModelAdapterClient(props, mock(ModelLogService.class), mapper);
    }

    @Test
    void streamErrorsClassifyNetworkAbortTimeoutRateLimitAndUpstreamAuthConsistently() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());

        // 1. Mid-stream network reset after headers (truncated chunked stream -> IOException inside Future)
        server.createContext("/abort/chat/completions", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 1024); // promise 1024 bytes, close after 20 -> premature EOF IOException
            try (OutputStream os = exchange.getResponseBody()) {
                os.write("data: {\"choices\":[{\"delta\":{\"content\":\"hi\"}}]}\n\n".getBytes(StandardCharsets.UTF_8));
                os.flush();
            }
            exchange.close();
        });

        // 2. Slow stream -> timeout 504
        server.createContext("/slow/chat/completions", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            try {
                Thread.sleep(1500);
            } catch (InterruptedException ignored) {
            }
            exchange.close();
        });

        // 3. Upstream 429 -> MODEL_RATE_LIMITED (429)
        server.createContext("/rate/chat/completions", exchange -> {
            byte[] body = "{\"error\":\"rate limit sk-test-secret-do-not-leak-987654321\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(429, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });

        // 4. Upstream 401 -> MODEL_CALL_FAILED (502, NOT local 401)
        server.createContext("/authfail/chat/completions", exchange -> {
            byte[] body = "{\"error\":\"invalid key\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(401, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });

        server.start();
        int port = server.getAddress().getPort();
        ChatRequest req = ChatRequest.of("p1", "STUDENT_QA", "sys", List.of(new ChatMessageInput("user", "hi")));
        try {
            // Mid-stream abort -> 503 UPSTREAM_NETWORK_ERROR
            var abortClient = clientFor("http://127.0.0.1:" + port + "/abort", 3000);
            assertThatThrownBy(() -> abortClient.streamChat(req, d -> {}))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode")
                    .isEqualTo(ErrorCode.UPSTREAM_NETWORK_ERROR);

            // Slow read -> 504 MODEL_OR_SANDBOX_TIMEOUT
            var slowClient = clientFor("http://127.0.0.1:" + port + "/slow", 200);
            assertThatThrownBy(() -> slowClient.streamChat(req, d -> {}))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode")
                    .isEqualTo(ErrorCode.MODEL_OR_SANDBOX_TIMEOUT);

            // Upstream 429 -> 429 MODEL_RATE_LIMITED, no key leaked
            var rateClient = clientFor("http://127.0.0.1:" + port + "/rate", 2000);
            assertThatThrownBy(() -> rateClient.streamChat(req, d -> {}))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> {
                        BusinessException be = (BusinessException) ex;
                        assertThat(be.getErrorCode()).isEqualTo(ErrorCode.MODEL_RATE_LIMITED);
                        assertThat(be.getMessage()).doesNotContain("sk-test-secret");
                    });

            // Upstream 401 -> 502 MODEL_CALL_FAILED (never misclassified as local user 401!)
            var authFailClient = clientFor("http://127.0.0.1:" + port + "/authfail", 2000);
            assertThatThrownBy(() -> authFailClient.streamChat(req, d -> {}))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode")
                    .isEqualTo(ErrorCode.MODEL_CALL_FAILED);

            // Active cancellation propagates promptly while upstream is stalled
            AtomicBoolean cancelled = new AtomicBoolean(false);
            var cancelClient = clientFor("http://127.0.0.1:" + port + "/slow", 5000);
            Thread.startVirtualThread(() -> {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException ignored) {
                }
                cancelled.set(true);
            });
            long t0 = System.currentTimeMillis();
            assertThatThrownBy(() -> cancelClient.streamChat(req, d -> {}, cancelled::get))
                    .isInstanceOf(CancellationException.class);
            assertThat(System.currentTimeMillis() - t0).isLessThan(1000L);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void asrCapabilityAndInvocationShareSingleSourceOfTruth() {
        // 1. Remote ASR URL without ASR_API_KEY (even with DeepSeek AI_API_KEY set) -> NOT available
        AiProperties remoteNoKey = new AiProperties();
        remoteNoKey.setMock(false);
        remoteNoKey.setApiKey("sk-deepseek-key-only");
        remoteNoKey.getAsr().setProvider("auto");
        remoteNoKey.getAsr().setBaseUrl("https://api.openai.com/v1");
        remoteNoKey.getAsr().setApiKey("");

        var client1 = new OpenAiCompatibleModelAdapterClient(remoteNoKey, mock(ModelLogService.class), mapper);
        var svc1 = new AudioTranscribeService(client1, new InfraProperties(), remoteNoKey);
        var cap1 = svc1.getCapability();
        assertThat(cap1.configured()).isFalse();
        assertThat(cap1.available()).isFalse();
        assertThat(cap1.state()).isEqualTo("unconfigured");
        assertThatThrownBy(() -> client1.transcribeAudio("nonexistent.webm"))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.ASR_UNAVAILABLE);

        // 2. Local ASR endpoint without key -> available (local exemption preserved)
        AiProperties localNoKey = new AiProperties();
        localNoKey.setMock(false);
        localNoKey.getAsr().setProvider("auto");
        localNoKey.getAsr().setBaseUrl("http://127.0.0.1:9000/v1");
        localNoKey.getAsr().setApiKey("");

        var svc2 = new AudioTranscribeService(
                new OpenAiCompatibleModelAdapterClient(localNoKey, mock(ModelLogService.class), mapper),
                new InfraProperties(), localNoKey);
        assertThat(svc2.getCapability().configured()).isTrue();
        assertThat(svc2.getCapability().available()).isTrue();
        assertThat(svc2.getCapability().state()).isEqualTo("configured");

        // 3. Explicitly disabled ASR -> disabled
        AiProperties disabled = new AiProperties();
        disabled.setMock(false);
        disabled.getAsr().setProvider("disabled");
        disabled.getAsr().setBaseUrl("http://127.0.0.1:9000/v1");
        var svc3 = new AudioTranscribeService(
                new OpenAiCompatibleModelAdapterClient(disabled, mock(ModelLogService.class), mapper),
                new InfraProperties(), disabled);
        assertThat(svc3.getCapability().configured()).isFalse();
        assertThat(svc3.getCapability().available()).isFalse();
        assertThat(svc3.getCapability().state()).isEqualTo("disabled");
    }
}
