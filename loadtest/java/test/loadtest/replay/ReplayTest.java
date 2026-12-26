package loadtest.replay;

import io.github.iy88.project2.qa.prompt.QaPrompts;

import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.DeltaKind;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.GenerationDelta;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.GenerationRequest;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.Message;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.RerankRequest;
import io.github.iy88.project2.llm.TextEmbeddingModel;
import io.github.iy88.project2.qa.rag.RetrievalPlanParser;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

public final class ReplayTest {
    private static final String MODEL = "fixture-model";

    private ReplayTest() {
    }

    public static void main(String[] args) {
        generation();
        embeddingAndRerank();
        faults();
        recorder();
        System.out.println("Replay tests passed");
    }

    private static void generation() {
        var replay = replay("none", 1);
        var evidence = Message.user("<context version=\"v\"><rag_context version=\"v\">"
                + "<allowed_citation_numbers>3,4</allowed_citation_numbers></rag_context></context>");
        var request = new GenerationRequest(List.of(Message.system("Answer the question"), evidence,
                Message.user(Recorder.QUESTION)), MODEL, 512, null, null, true);
        var deltas = new ArrayList<GenerationDelta>();
        var answer = replay.stream(request, deltas::add);
        check(deltas.size() > 2 && deltas.getFirst().kind() == DeltaKind.THINKING, "stream channels");
        String body = deltas.stream().filter(delta -> delta.kind() == DeltaKind.CONTENT)
                .map(GenerationDelta::text).reduce("", String::concat);
        check(body.equals(answer.text()) && body.contains("[cite:3]") && answer.usage().outputTokens() > 0,
                "stream body/usage");
        check(answer.metadata().provider().equals("dashscope")
                && answer.metadata().model().equals(MODEL), "generation metadata");
        var noEvidence = replay.stream(question("Answer the question"), delta -> { });
        check(!answer.providerRequestId().equals(noEvidence.providerRequestId())
                && !noEvidence.text().contains("[cite:"), "request IDs and citation scoping");
        var plan = replay.stream(question(QaPrompts.plan(4)), delta -> { });
        check(!RetrievalPlanParser.parse(plan.text(), Recorder.QUESTION, 4).fallback(), "valid plan");
        var title = replay.stream(question(QaPrompts.titleSystem()), delta -> { });
        check(title.text().strip().equals(Recorder.TITLE), "title");
        var cancellation = new IllegalStateException("abort");
        try {
            replay.stream(request, delta -> { throw cancellation; });
            throw new AssertionError("callback failure lost");
        } catch (IllegalStateException observed) {
            check(observed == cancellation, "callback failure identity");
        }
    }

    private static void embeddingAndRerank() {
        var replay = replay("none", 1);
        var request = new TextEmbeddingModel.Request(List.of(Recorder.PRIMARY_DOCUMENT, Recorder.CONTROL_DOCUMENT),
                TextEmbeddingModel.TextType.DOCUMENT, MODEL, 1024);
        var document = replay.embed(request);
        var again = replay.embed(request);
        check(document.items().size() == 2 && document.items().getLast().index() == 1
                && document.items().getFirst().vector().length == 1024 && document.totalTokens() > 0,
                "document embeddings shape");
        check(!document.requestId().equals(again.requestId())
                && Arrays.equals(document.items().getFirst().vector(), again.items().getFirst().vector()),
                "deterministic embeddings and separate IDs");
        var query = replay.embed(new TextEmbeddingModel.Request(List.of(Recorder.QUESTION),
                TextEmbeddingModel.TextType.QUERY, MODEL, 1024));
        check(query.items().size() == 1 && query.totalTokens() > 0, "query embedding");
        var rank = replay.rerank(new RerankRequest(MODEL, Recorder.QUESTION,
                List.of("图书馆借阅通知", Recorder.PRIMARY_DOCUMENT, Recorder.CONTROL_DOCUMENT), 2));
        check(rank.items().size() == 2 && rank.items().getFirst().index() == 1
                && rank.usage().totalTokens() > 0, "rank shape and relevance");
    }

    private static void faults() {
        var request = question("Answer the question");
        var limited = replay("rate-limit", 2);
        limited.stream(request, delta -> { });
        try {
            limited.stream(request, delta -> { throw new AssertionError("early payload"); });
            throw new AssertionError("missing 429");
        } catch (GenerationProvider.CallFailure failure) {
            check(failure.httpStatusCode() == 429 && failure.retryable() && !failure.unknownOutcome(), "429");
        }
        check(limited.injectionCount() == 1, "only injected attempts count");
        for (String fault : List.of("generation-timeout", "mid-stream")) {
            var provider = replay(fault, 1);
            var deltas = new ArrayList<GenerationDelta>();
            try {
                provider.stream(request, deltas::add);
                throw new AssertionError("missing timeout");
            } catch (GenerationProvider.CallFailure failure) {
                check(failure.sent() && failure.unknownOutcome() && !failure.retryable()
                        && provider.injectionCount() == 1
                        && deltas.size() == (fault.equals("mid-stream") ? 1 : 0), "timeout outcomes");
                if (fault.equals("mid-stream")) {
                    var first = ReplayProfile.load().answer().chunks().stream().filter(c -> !c.text().isEmpty())
                            .findFirst().orElseThrow();
                    check(failure.providerRequestId() != null && failure.usage().equals(first.usage())
                            && failure.errorCode().equals("GENERATION_IDLE_TIMEOUT")
                            && failure.usage().outputTokens() < ReplayProfile.load().answer().usage().outputTokens(),
                            "only observed usage is billed");
                } else {
                    check(failure.providerRequestId() == null && !failure.usage().hasReportedUsage()
                            && failure.errorCode().equals("GENERATION_FIRST_RESPONSE_TIMEOUT"), "timeout before first frame");
                }
            }
        }
        try {
            replay("embedding-unavailable", 1).embed(new TextEmbeddingModel.Request(List.of(Recorder.QUESTION),
                    TextEmbeddingModel.TextType.QUERY, MODEL, 1024));
            throw new AssertionError("missing embedding failure");
        } catch (TextEmbeddingModel.CallFailure failure) {
            check(failure.sent() && "EMBEDDING_UNAVAILABLE".equals(failure.errorCode()), "embedding failure");
        }
        try {
            replay("rerank-unavailable", 1).rerank(new RerankRequest(MODEL, Recorder.QUESTION,
                    List.of(Recorder.PRIMARY_DOCUMENT), 1));
            throw new AssertionError("missing rerank failure");
        } catch (GenerationProvider.CallFailure failure) {
            check(failure.httpStatusCode() == 503 && failure.retryable(), "rerank failure");
        }
    }

    private static void recorder() {
        var calls = new ArrayList<String>();
        var recorded = Recorder.record(new FakeGeneration(), request -> fakeCapture(request, false), ReplayTest::fakeEmbedding,
                MODEL, MODEL, MODEL, 2, calls::add);
        check(calls.equals(List.of("answer", "plan", "title", "rerank", "document embedding", "query embedding")),
                "recorder call cap and order");
        String json = ReplayProfile.JSON.toJson(recorded);
        check(!json.contains("provider-id") && !json.contains(MODEL)
                && ReplayProfile.JSON.fromJson(json, ReplayProfile.class).equals(recorded), "sanitized tape");
        calls.clear();
        try {
            Recorder.record(new FakeGeneration(), request -> fakeCapture(request, true), request -> { throw new AssertionError("unexpected embedding"); },
                    MODEL, MODEL, MODEL, 2, calls::add);
            throw new AssertionError("invalid response recorded");
        } catch (IllegalArgumentException expected) {
            check(calls.equals(List.of("answer")), "recorder stops after bad response");
        }
    }

    private static TextEmbeddingModel.Result fakeEmbedding(TextEmbeddingModel.Request request) {
        check(request.texts().size() == 1 && request.dimensions() == 2, "bounded synthetic embedding");
        return new TextEmbeddingModel.Result("provider-id", 11L, 11L, List.of(
                new TextEmbeddingModel.Item(0, new float[] {0.6F, 0.8F})));
    }

    private static ReplayProfile.Stream fakeCapture(GenerationRequest request, boolean invalid) {
        check(request.maxOutputTokens() <= 384 && request.messages().size() == 2, "bounded generation input");
        String content = invalid ? Recorder.ANSWER + " https://example.test/unsafe"
                : request.maxOutputTokens() == 384 ? Recorder.ANSWER : request.messages().getLast().text();
        return new ReplayProfile.Stream(List.of(new ReplayProfile.Chunk(2, content,
                new GenerationProvider.Usage(12L, 10L, 22L, 2L, null, 1L))), 1);
    }

    private record FakeGeneration() implements GenerationProvider {
        @Override
        public String provider() {
            return "offline";
        }

        @Override
        public GenerationResult stream(GenerationRequest request, Consumer<GenerationDelta> onDelta) {
            throw new AssertionError("capture must use the SDK frame source");
        }

        @Override
        public RerankResult rerank(RerankRequest request) {
            check(request.documents().size() == 3 && request.topN() == 3, "bounded ranking");
            return new RerankResult("provider-id", List.of(new RerankItem(0, 0.9), new RerankItem(1, 0.8),
                    new RerankItem(2, 0.7)), new Usage(15L, null, 15L, null));
        }
    }

    private static GenerationRequest question(String system) {
        return new GenerationRequest(List.of(Message.system(system), Message.user(Recorder.QUESTION)), MODEL, 512);
    }

    private static ReplayProvider replay(String fault, int every) {
        return ReplayProvider.fromClasspath(MODEL, 0, fault, every, 1);
    }

    private static void check(boolean condition, String context) {
        if (!condition) {
            throw new AssertionError(context);
        }
    }
}
