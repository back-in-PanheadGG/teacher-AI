package com.teacherai.block1.ai;

import com.sun.net.httpserver.HttpServer;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.model.ChatMessageInput;
import com.teacherai.contract.model.ChatRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * R1 + P2-03 回归测试：验证流式降级无递归、请求次数与 stream 字段严格有界、
 * 取消信号保留、首字后异常不重发，以及流式与非流式 HTTP 错误映射完全一致。
 */
class ModelStreamingFallbackAndErrorTest {

    private final ObjectMapper mapper = JsonMapper.builder().build();

    private static final int MAX_REQUESTS_GUARD = 5;

    private record ProbeResponse(int status, String contentType, String body, boolean truncateHalfway, long delayMs) {
        static ProbeResponse json(int status, String body) {
            return new ProbeResponse(status, "application/json", body, false, 0);
        }

        static ProbeResponse sse(String body) {
            return new ProbeResponse(200, "text/event-stream", body, false, 0);
        }
    }

    private OpenAiCompatibleModelAdapterClient clientFor(String baseUrl, int readTimeoutMs, ModelLogService logService) {
        AiProperties props = new AiProperties();
        props.setMock(false);
        props.setBaseUrl(baseUrl);
        props.setApiKey("sk-round3-test-key-not-secret-12345");
        props.setConnectTimeoutMs(2000);
        props.setReadTimeoutMs(readTimeoutMs);
        props.setMaxRetries(0);
        return new OpenAiCompatibleModelAdapterClient(props, logService, mapper);
    }

    private ChatRequest sampleRequest() {
        return ChatRequest.of("proj-r1", "STUDENT_QA", "你是助教", List.of(new ChatMessageInput("user", "请解释一次函数")));
    }

    private void withMockServer(BiFunction<Boolean, Integer, ProbeResponse> handler,
                                ThrowingBiConsumer<String, List<String>> testBody) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        List<String> recordedKinds = new CopyOnWriteArrayList<>();
        AtomicInteger counter = new AtomicInteger(0);

        server.createContext("/chat/completions", exchange -> {
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            boolean isStream = reqBody.replace(" ", "").contains("\"stream\":true");
            int seq = counter.incrementAndGet();
            recordedKinds.add(isStream ? "stream" : "chat");

            if (seq > MAX_REQUESTS_GUARD) {
                byte[] guard = "{\"error\":\"guard-exceeded\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(429, guard.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(guard);
                }
                exchange.close();
                return;
            }

            ProbeResponse resp = handler.apply(isStream, seq);
            if (resp.delayMs() > 0) {
                try {
                    Thread.sleep(resp.delayMs());
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            exchange.getResponseHeaders().set("Content-Type", resp.contentType());
            byte[] out = resp.body().getBytes(StandardCharsets.UTF_8);
            if (resp.truncateHalfway()) {
                exchange.sendResponseHeaders(resp.status(), out.length + 512);
            } else {
                exchange.sendResponseHeaders(resp.status(), out.length);
            }
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(out);
                os.flush();
            }
            exchange.close();
        });

        server.start();
        try {
            testBody.accept("http://127.0.0.1:" + server.getAddress().getPort(), recordedKinds);
        } finally {
            server.stop(0);
        }
    }

    @FunctionalInterface
    interface ThrowingBiConsumer<A, B> {
        void accept(A a, B b) throws Exception;
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void normalSseSendsExactlyOneStreamRequest() throws Exception {
        ModelLogService logService = mock(ModelLogService.class);
        withMockServer((isStream, seq) -> ProbeResponse.sse(
                "data: {\"choices\":[{\"delta\":{\"content\":\"你好\"}}]}\n\n"
                        + "data: {\"choices\":[{\"delta\":{\"content\":\"世界\"}}]}\n\n"
                        + "data: [DONE]\n\n"
        ), (baseUrl, kinds) -> {
            var client = clientFor(baseUrl, 3000, logService);
            List<String> deltas = new ArrayList<>();
            String result = client.streamChat(sampleRequest(), deltas::add, () -> false);
            assertThat(result).isEqualTo("你好世界");
            assertThat(deltas).containsExactly("你好", "世界");
            assertThat(kinds).containsExactly("stream");
            verify(logService, times(1)).recordSuccess(anyString(), anyString(), anyString(), anyLong(), anyInt());
        });
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void unsupportedStreamStatuses404_405_501AndEmpty200FallbackOnceToNonStreamChat() throws Exception {
        for (int unsupportedStatus : List.of(404, 405, 501)) {
            ModelLogService logService = mock(ModelLogService.class);
            withMockServer((isStream, seq) -> {
                if (isStream) {
                    return ProbeResponse.json(unsupportedStatus, "{\"error\":\"stream not supported\"}");
                }
                return ProbeResponse.json(200, "{\"choices\":[{\"message\":{\"content\":\"非流式降级回答\"}}]}");
            }, (baseUrl, kinds) -> {
                var client = clientFor(baseUrl, 3000, logService);
                List<String> deltas = new ArrayList<>();
                String result = client.streamChat(sampleRequest(), deltas::add, () -> false);
                assertThat(result).isEqualTo("非流式降级回答");
                assertThat(deltas).containsExactly("非流式降级回答");
                assertThat(kinds).as("HTTP %d should trigger exactly [stream, chat]", unsupportedStatus)
                        .containsExactly("stream", "chat");
                verify(logService, times(1)).recordSuccess(anyString(), anyString(), anyString(), anyLong(), anyInt());
            });
        }

        // 200 empty SSE stream -> bounded fallback [stream, chat]
        ModelLogService emptyLog = mock(ModelLogService.class);
        withMockServer((isStream, seq) -> {
            if (isStream) {
                return ProbeResponse.sse("data: [DONE]\n\n");
            }
            return ProbeResponse.json(200, "{\"choices\":[{\"message\":{\"content\":\"空流降级回答\"}}]}");
        }, (baseUrl, kinds) -> {
            var client = clientFor(baseUrl, 3000, emptyLog);
            List<String> deltas = new ArrayList<>();
            String result = client.streamChat(sampleRequest(), deltas::add, () -> false);
            assertThat(result).isEqualTo("空流降级回答");
            assertThat(deltas).containsExactly("空流降级回答");
            assertThat(kinds).containsExactly("stream", "chat");
            verify(emptyLog, times(1)).recordSuccess(anyString(), anyString(), anyString(), anyLong(), anyInt());
        });
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void legacyTwoArgStreamChatFallbackIsAlsoNonRecursive() throws Exception {
        ModelLogService logService = mock(ModelLogService.class);
        withMockServer((isStream, seq) -> {
            if (isStream) {
                return ProbeResponse.json(404, "{\"error\":\"no stream\"}");
            }
            return ProbeResponse.json(200, "{\"choices\":[{\"message\":{\"content\":\"二参兼容成功\"}}]}");
        }, (baseUrl, kinds) -> {
            var client = clientFor(baseUrl, 3000, logService);
            List<String> deltas = new ArrayList<>();
            String result = client.streamChat(sampleRequest(), deltas::add);
            assertThat(result).isEqualTo("二参兼容成功");
            assertThat(deltas).containsExactly("二参兼容成功");
            assertThat(kinds).containsExactly("stream", "chat");
        });
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void cancelledRequestDoesNotInvokeNonStreamFallback() throws Exception {
        AtomicBoolean cancelled = new AtomicBoolean(false);
        ModelLogService logService = mock(ModelLogService.class);
        withMockServer((isStream, seq) -> {
            // Cancel right as upstream responds 404 to stream
            cancelled.set(true);
            return ProbeResponse.json(404, "{\"error\":\"no stream\"}");
        }, (baseUrl, kinds) -> {
            var client = clientFor(baseUrl, 3000, logService);
            assertThatThrownBy(() -> client.streamChat(sampleRequest(), d -> {}, cancelled::get))
                    .isInstanceOf(CancellationException.class);
            assertThat(kinds).containsExactly("stream");
        });
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void midStreamFailureAfterFirstDeltaDoesNotResendOrFallback() throws Exception {
        ModelLogService logService = mock(ModelLogService.class);
        withMockServer((isStream, seq) -> {
            if (isStream) {
                return new ProbeResponse(200, "text/event-stream",
                        "data: {\"choices\":[{\"delta\":{\"content\":\"第一部分\"}}]}\n\n", true, 0);
            }
            return ProbeResponse.json(200, "{\"choices\":[{\"message\":{\"content\":\"不应重发\"}}]}");
        }, (baseUrl, kinds) -> {
            var client = clientFor(baseUrl, 3000, logService);
            List<String> deltas = new ArrayList<>();
            assertThatThrownBy(() -> client.streamChat(sampleRequest(), deltas::add, () -> false))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode")
                    .isEqualTo(ErrorCode.UPSTREAM_NETWORK_ERROR);
            assertThat(deltas).containsExactly("第一部分");
            assertThat(kinds).containsExactly("stream");
        });
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void streamAndChatMapUpstreamHttpStatusCodesIdentically() throws Exception {
        int[][] cases = {
                {429, 429},
                {503, 503},
                {504, 504},
                {401, 502},
                {403, 502},
                {500, 502},
        };
        for (int[] pair : cases) {
            int upstream = pair[0];
            int expectedHttp = pair[1];
            withMockServer((isStream, seq) -> ProbeResponse.json(upstream, "{\"error\":\"upstream-" + upstream + "\"}"),
                    (baseUrl, kinds) -> {
                        var client = clientFor(baseUrl, 2000, mock(ModelLogService.class));
                        assertThatThrownBy(() -> client.streamChat(sampleRequest(), d -> {}, () -> false))
                                .isInstanceOf(BusinessException.class)
                                .satisfies(ex -> assertThat(((BusinessException) ex).getErrorCode().getHttpStatus())
                                        .as("streamChat HTTP %d -> %d", upstream, expectedHttp)
                                        .isEqualTo(expectedHttp));
                        assertThatThrownBy(() -> client.chat(sampleRequest()))
                                .isInstanceOf(BusinessException.class)
                                .satisfies(ex -> assertThat(((BusinessException) ex).getErrorCode().getHttpStatus())
                                        .as("chat HTTP %d -> %d", upstream, expectedHttp)
                                        .isEqualTo(expectedHttp));
                        assertThat(kinds).containsExactly("stream", "chat");
                    });
        }

        // Read timeout -> 504 on both stream and chat (AiProperties clamps min readTimeoutMs to 1000ms)
        withMockServer((isStream, seq) -> new ProbeResponse(200, "application/json", "{}", false, 1500),
                (baseUrl, kinds) -> {
                    var client = clientFor(baseUrl, 1000, mock(ModelLogService.class));
                    assertThatThrownBy(() -> client.streamChat(sampleRequest(), d -> {}, () -> false))
                            .isInstanceOf(BusinessException.class)
                            .satisfies(ex -> assertThat(((BusinessException) ex).getErrorCode().getHttpStatus()).isEqualTo(504));
                    assertThatThrownBy(() -> client.chat(sampleRequest()))
                            .isInstanceOf(BusinessException.class)
                            .satisfies(ex -> assertThat(((BusinessException) ex).getErrorCode().getHttpStatus()).isEqualTo(504));
                });

        // Unreachable port -> 503 on both stream and chat
        int closedPort;
        try (java.net.ServerSocket ss = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            closedPort = ss.getLocalPort();
        }
        var unreachableClient = clientFor("http://127.0.0.1:" + closedPort, 5000, mock(ModelLogService.class));
        assertThatThrownBy(() -> unreachableClient.streamChat(sampleRequest(), d -> {}, () -> false))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getErrorCode().getHttpStatus()).isEqualTo(503));
        assertThatThrownBy(() -> unreachableClient.chat(sampleRequest()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getErrorCode().getHttpStatus()).isEqualTo(503));
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void n2_prematureCleanEofWithoutDoneOrFinishReasonFailsWithoutFallbackAndValidFinishReasonSucceeds() throws Exception {
        // 1. First delta followed by clean HTTP EOF without [DONE] or finish_reason -> MUST fail, NO fallback/resend
        ModelLogService prematureLog = mock(ModelLogService.class);
        withMockServer((isStream, seq) -> {
            if (isStream) {
                return ProbeResponse.sse("data: {\"choices\":[{\"delta\":{\"content\":\"残缺前半段\"}}]}\n\n");
            }
            return ProbeResponse.json(200, "{\"choices\":[{\"message\":{\"content\":\"不应补发\"}}]}");
        }, (baseUrl, kinds) -> {
            var client = clientFor(baseUrl, 3000, prematureLog);
            List<String> deltas = new ArrayList<>();
            assertThatThrownBy(() -> client.streamChat(sampleRequest(), deltas::add, () -> false))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode")
                    .isEqualTo(ErrorCode.MODEL_CALL_FAILED);
            assertThat(deltas).containsExactly("残缺前半段");
            assertThat(kinds).containsExactly("stream");
        });

        // 2. Valid finish_reason="stop" without [DONE] -> succeeds cleanly
        ModelLogService finishLog = mock(ModelLogService.class);
        withMockServer((isStream, seq) -> ProbeResponse.sse(
                "data: {\"choices\":[{\"delta\":{\"content\":\"完整\"}}]}\n\n"
                        + "data: {\"choices\":[{\"delta\":{\"content\":\"回答\"},\"finish_reason\":\"stop\"}]}\n\n"
        ), (baseUrl, kinds) -> {
            var client = clientFor(baseUrl, 3000, finishLog);
            List<String> deltas = new ArrayList<>();
            String result = client.streamChat(sampleRequest(), deltas::add, () -> false);
            assertThat(result).isEqualTo("完整回答");
            assertThat(deltas).containsExactly("完整", "回答");
            assertThat(kinds).containsExactly("stream");
            verify(finishLog, times(1)).recordSuccess(anyString(), anyString(), anyString(), anyLong(), anyInt());
        });

        // 3. finish_reason="error" -> fails without retry/fallback
        ModelLogService errorFinishLog = mock(ModelLogService.class);
        withMockServer((isStream, seq) -> ProbeResponse.sse(
                "data: {\"choices\":[{\"delta\":{\"content\":\"半句\"}}]}\n\n"
                        + "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"error\"}]}\n\n"
        ), (baseUrl, kinds) -> {
            var client = clientFor(baseUrl, 3000, errorFinishLog);
            assertThatThrownBy(() -> client.streamChat(sampleRequest(), d -> {}, () -> false))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode")
                    .isEqualTo(ErrorCode.MODEL_CALL_FAILED);
            assertThat(kinds).containsExactly("stream");
        });
    }
}
