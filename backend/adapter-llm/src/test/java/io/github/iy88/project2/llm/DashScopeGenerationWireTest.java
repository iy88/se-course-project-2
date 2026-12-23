package io.github.iy88.project2.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.CallFailure;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.GenerationOptions;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.GenerationRequest;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.Image;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.Message;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.ReasoningEffort;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.ThinkingOptions;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class DashScopeGenerationWireTest {
    private static final String GENERATION_PATH = "/api/v1/services/aigc/multimodal-generation/generation";
    private static final byte[] SSE_RESPONSE = ("data: " + """
            {"request_id":"fixture","output":{"choices":[{"finish_reason":"stop","message":{"role":"assistant",\
            "content":[{"text":"OK"}]}}]},"usage":{"input_tokens":5,"output_tokens":2,"total_tokens":7,\
            "input_tokens_details":{"cached_tokens":3}}}

            """).getBytes(StandardCharsets.UTF_8);

    @ParameterizedTest
    @MethodSource("thinkingOptions")
    void serializesTheRequestedThinkingOptionsOverHttp(Boolean enableThinking, ReasoningEffort effort,
            String expectedWireEffort, String outputParameter, long outputReservation) throws IOException {
        var body = new AtomicReference<JsonObject>();
        var method = new AtomicReference<String>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext(GENERATION_PATH, exchange -> {
                try (exchange) {
                    method.set(exchange.getRequestMethod());
                    body.set(JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(),
                            StandardCharsets.UTF_8)).getAsJsonObject());
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                    exchange.sendResponseHeaders(200, SSE_RESPONSE.length);
                    exchange.getResponseBody().write(SSE_RESPONSE);
                }
            });
            server.start();
            var endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1");
            var provider = new DashScopeGenerationProvider(endpoint, "synthetic-fixture-key", 2000);
            var options = new GenerationOptions(256, null, null, new ThinkingOptions(enableThinking, effort));
            var result = provider.stream(new GenerationRequest(List.of(Message.user("Fixture")),
                    DashScopeGenerationProvider.VERIFIED_VISION_MODEL, options), ignored -> { });

            assertEquals("OK", result.text());
            assertEquals(7L, result.usage().totalTokens());
            assertEquals(options, result.metadata().requestedOptions());
            assertEquals(options, result.metadata().appliedOptions());
            assertEquals(outputReservation, provider.outputTokenUpperBound(options));
            assertEquals("POST", method.get());
            assertEquals(DashScopeGenerationProvider.VERIFIED_VISION_MODEL, body.get().get("model").getAsString());
            var parameters = body.get().getAsJsonObject("parameters");
            if (enableThinking == null) {
                assertFalse(parameters.has("enable_thinking"));
            } else {
                assertEquals(enableThinking, parameters.get("enable_thinking").getAsBoolean());
            }
            if (expectedWireEffort == null) {
                assertFalse(parameters.has("reasoning_effort"));
                assertFalse(parameters.has("max_completion_tokens"));
            } else {
                assertEquals(expectedWireEffort, parameters.get("reasoning_effort").getAsString());
                assertFalse(parameters.has("max_tokens"));
            }
            assertEquals(256, parameters.get(outputParameter).getAsInt());
            assertFalse(parameters.has("thinking_budget"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    @Timeout(12)
    void preservesThePreviousTurnAsTheWirePrefixWhenTheFollowUpAddsImages() throws IOException {
        var postedMessages = new AtomicReference<JsonArray>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext(GENERATION_PATH, exchange -> {
                try (exchange) {
                    var body = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(),
                            StandardCharsets.UTF_8)).getAsJsonObject();
                    postedMessages.set(body.getAsJsonObject("input").getAsJsonArray("messages"));
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                    exchange.sendResponseHeaders(200, SSE_RESPONSE.length);
                    exchange.getResponseBody().write(SSE_RESPONSE);
                }
            });
            server.start();
            var endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1");
            var provider = new DashScopeGenerationProvider(endpoint, "synthetic-fixture-key", 2000);
            String model = DashScopeGenerationProvider.VERIFIED_VISION_MODEL;
            var system = Message.system("System prompt");
            var origin = Message.user("Session origin");
            var firstAttachments = Message.user("First turn attachments: 1,2", List.of(
                    new Image("image/png", new byte[] {1}), new Image("image/jpeg", new byte[] {2})));
            var firstQuestion = Message.user("Describe these images.\n");
            var firstTurn = new GenerationRequest(List.of(system, origin, firstAttachments, firstQuestion), model, 64);
            var firstResult = provider.stream(firstTurn, ignored -> { });
            var firstWireMessages = postedMessages.get();

            var followUpAttachments = Message.user("Second turn attachments: 3",
                    List.of(new Image("image/png", new byte[] {3})));
            var evidence = Message.user("Current evidence: 4", List.of(new Image("image/jpeg", new byte[] {4})));
            var followUp = new GenerationRequest(List.of(system, origin, firstAttachments, firstQuestion,
                    Message.assistant(firstResult.text()), followUpAttachments, evidence,
                    Message.user("Compare the new figure.")), model, 64);
            var followUpResult = provider.stream(followUp, ignored -> { });
            var followUpWireMessages = postedMessages.get();

            assertEquals(4, firstWireMessages.size());
            for (int index = 0; index < firstWireMessages.size(); index++) {
                assertEquals(firstWireMessages.get(index), followUpWireMessages.get(index));
            }
            assertEquals(JsonParser.parseString("""
                    [
                      {"role":"system","content":[{"text":"System prompt"}]},
                      {"role":"user","content":[{"text":"Session origin"}]},
                      {"role":"user","content":[{"image":"data:image/png;base64,AQ==","max_pixels":2621440},
                        {"image":"data:image/jpeg;base64,Ag==","max_pixels":2621440},
                        {"text":"First turn attachments: 1,2"}]},
                      {"role":"user","content":[{"text":"Describe these images.\\n"}]},
                      {"role":"assistant","content":[{"text":"OK"}]},
                      {"role":"user","content":[{"image":"data:image/png;base64,Aw==","max_pixels":2621440},
                        {"text":"Second turn attachments: 3"}]},
                      {"role":"user","content":[{"image":"data:image/jpeg;base64,BA==","max_pixels":2621440},
                        {"text":"Current evidence: 4"}]},
                      {"role":"user","content":[{"text":"Compare the new figure."}]}
                    ]
                    """), followUpWireMessages);
            assertEquals(3L, followUpResult.usage().cacheHitInputTokens());
        } finally {
            server.stop(0);
        }
    }

    @Test
    @Timeout(12)
    void sseKeepalivesAfterPartialOutputDoNotExtendTheSdkIdleWindow() throws IOException {
        var requests = new AtomicInteger();
        var deltas = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext(GENERATION_PATH, exchange -> {
                try (exchange) {
                    requests.incrementAndGet();
                    exchange.getRequestBody().transferTo(java.io.OutputStream.nullOutputStream());
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                    exchange.sendResponseHeaders(200, 0);
                    var response = exchange.getResponseBody();
                    response.write(("data: " + """
                            {"request_id":"stall","output":{"choices":[{"message":{"role":"assistant",\
                            "content":[{"text":"partial"}]}}]}}

                            """).getBytes(StandardCharsets.UTF_8));
                    for (int i = 0; i < 40; i++) {
                        response.write(": keepalive\n\n".getBytes(StandardCharsets.UTF_8));
                        response.flush();
                        Thread.sleep(50);
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            server.start();
            var endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1");
            var provider = new DashScopeGenerationProvider(endpoint, "synthetic-fixture-key", 5000, 1000, 4000, 350);
            var request = new GenerationRequest(List.of(Message.user("Fixture")),
                    DashScopeGenerationProvider.VERIFIED_VISION_MODEL,
                    new GenerationOptions(256, null, null, new ThinkingOptions(false, null)));
            var failure = assertThrows(CallFailure.class,
                    () -> provider.stream(request, ignored -> deltas.incrementAndGet()));
            assertEquals("GENERATION_IDLE_TIMEOUT", failure.errorCode());
            assertTrue(failure.unknownOutcome());
            assertFalse(failure.retryable());
            assertEquals(1, deltas.get());
            assertEquals(1, requests.get());
        } finally {
            server.stop(0);
        }
    }

    private static Stream<Arguments> thinkingOptions() {
        return Stream.of(
                Arguments.of(null, null, null, "max_tokens", 256L),
                Arguments.of(false, null, null, "max_tokens", 256L),
                Arguments.of(true, null, null, "max_tokens", 256L),
                Arguments.of(true, ReasoningEffort.LOW, "low", "max_completion_tokens", 266L),
                Arguments.of(true, ReasoningEffort.MEDIUM, "medium", "max_completion_tokens", 266L),
                Arguments.of(true, ReasoningEffort.HIGH, "xhigh", "max_completion_tokens", 266L));
    }
}
