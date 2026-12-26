package loadtest.replay;

import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.qa.prompt.QaPrompts;
import io.github.iy88.project2.qa.rag.PlanSettings;
import io.github.iy88.project2.llm.TextEmbeddingModel;
import io.github.iy88.project2.llm.TextEmbeddingModel.Item;
import io.github.iy88.project2.llm.TextEmbeddingModel.Request;
import io.github.iy88.project2.llm.TextEmbeddingModel.Result;
import io.github.iy88.project2.llm.TextEmbeddingModel.TextType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Offline responses for the production execution and accounting paths. */
public final class ReplayProvider implements GenerationProvider {
    private static final Set<String> PLANS = java.util.stream.IntStream.rangeClosed(1, PlanSettings.MAX_SUBQUERIES_LIMIT)
            .mapToObj(QaPrompts::plan).collect(java.util.stream.Collectors.toUnmodifiableSet());
    private static final String TITLE = QaPrompts.titleSystem();
    private static final String REASONING = ReplayPrompts.read("reasoning.txt");
    private static final String PROVIDER = "dashscope";
    private static final Pattern CITATION = Pattern.compile("<allowed_citation_numbers>([0-9]+)");
    private static final int MAX_FAULT_WAIT_MS = 120_000;
    private final ReplayProfile fixture;
    private final ProviderCapabilities capabilities;
    private final double speed;
    private final Fault fault;
    private final int every;
    private final int timeoutMs;
    private final String instance = "replay-" + UUID.randomUUID() + "-";
    private final AtomicLong injected = new AtomicLong();
    private final AtomicLong requestNumber = new AtomicLong();
    private final AtomicLong answerNumber = new AtomicLong();
    private final AtomicLong rerankNumber = new AtomicLong();
    private final AtomicLong embeddingNumber = new AtomicLong();

    public long injectionCount() {
        return injected.get();
    }

    public static ReplayProvider fromClasspath(String model, double speed, String fault,
            int every, int timeoutMs) {
        return new ReplayProvider(ReplayProfile.load(), model, speed,
                Fault.valueOf(fault.toUpperCase(Locale.ROOT).replace('-', '_')), every, timeoutMs);
    }

    ReplayProvider(ReplayProfile fixture, String model, double speed, Fault fault, int every,
            int timeoutMs) {
        if (!Double.isFinite(speed) || speed < 0 || speed > 100 || every < 1
                || timeoutMs < 1 || timeoutMs > MAX_FAULT_WAIT_MS) {
            throw new IllegalArgumentException("Invalid replay timing or fault frequency");
        }
        this.fixture = fixture;
        this.capabilities = new ProviderCapabilities(Set.of(model), Set.of(model));
        this.speed = speed;
        this.fault = fault;
        this.every = every;
        this.timeoutMs = timeoutMs;
    }

    enum Fault {
        NONE, RATE_LIMIT, GENERATION_TIMEOUT, MID_STREAM, EMBEDDING_UNAVAILABLE, RERANK_UNAVAILABLE
    }

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public ProviderCapabilities capabilities() {
        return capabilities;
    }

    @Override
    public GenerationResult stream(GenerationRequest request, Consumer<GenerationDelta> onDelta) {
        long start = System.nanoTime();
        String id = requestId();
        String system = request.messages().stream().filter(message -> message.role() == Role.SYSTEM)
                .findFirst().map(Message::text).orElse("");
        boolean isPlan = PLANS.contains(system);
        boolean isTitle = TITLE.equals(system);
        boolean answer = !isPlan && !isTitle;
        ReplayProfile.Stream trace = isPlan ? fixture.plan() : isTitle ? fixture.title() : fixture.answer();

        boolean inject = answer && answerNumber.incrementAndGet() % every == 0;
        if (inject && fault == Fault.RATE_LIMIT) {
            pause(trace.chunks().getFirst().delayMs());
            injected.incrementAndGet();
            throw new GenerationProvider.CallFailure(true, false, true, "GENERATION_RATE_LIMITED",
                    id, 429, Usage.EMPTY, null);
        }
        if (inject && fault == Fault.GENERATION_TIMEOUT) {
            pause(timeoutMs);
            injected.incrementAndGet();
            throw unknown("GENERATION_FIRST_RESPONSE_TIMEOUT", null, Usage.EMPTY);
        }

        StringBuilder body = new StringBuilder();
        String reasoning = "";
        for (ReplayProfile.Chunk chunk : trace.chunks()) {
            pause(chunk.delayMs());
            if (chunk.text().isEmpty()) continue;
            if (body.isEmpty() && answer && Boolean.TRUE.equals(request.enableThinking())) {
                reasoning = REASONING;
                onDelta.accept(GenerationDelta.thinking(reasoning));
                pause(65);
            }
            onDelta.accept(GenerationDelta.content(chunk.text()));
            body.append(chunk.text());
            if (inject && fault == Fault.MID_STREAM) {
                pause(timeoutMs);
                injected.incrementAndGet();
                throw unknown("GENERATION_IDLE_TIMEOUT", id, chunk.usage());
            }
        }
        if (answer) {
            String cite = citation(request.messages());
            if (!cite.isEmpty()) {
                onDelta.accept(GenerationDelta.content(cite));
                body.append(cite);
            }
        }
        pause(trace.finishMs());
        Usage usage = trace.usage();
        return new GenerationResult(id, "stop", usage, body.toString(), reasoning,
                new CallMetadata(provider(), request.model(), request.options(), request.options(), elapsed(start)));
    }

    @Override
    public RerankResult rerank(RerankRequest request) {
        long start = System.nanoTime();
        String id = requestId();
        pause(fixture.ranking().delayMs());
        if (rerankNumber.incrementAndGet() % every == 0 && fault == Fault.RERANK_UNAVAILABLE) {
            injected.incrementAndGet();
            throw new GenerationProvider.CallFailure(true, false, true, "RERANK_UNAVAILABLE",
                    id, 503, Usage.EMPTY, null);
        }
        List<Integer> order = new ArrayList<>();
        Set<String> queryTerms = terms(request.query());
        int[] overlaps = new int[request.documents().size()];
        for (int index = 0; index < overlaps.length; index++) {
            order.add(index);
            Set<String> documentTerms = terms(request.documents().get(index));
            overlaps[index] = (int) queryTerms.stream().filter(documentTerms::contains).count();
        }
        order.sort(Comparator.<Integer>comparingInt(index -> overlaps[index]).reversed());
        int count = request.topN() == null ? order.size() : request.topN();
        var items = new ArrayList<RerankItem>(count);
        var scores = fixture.ranking().scores();
        for (int index = 0; index < count; index++) {
            items.add(new RerankItem(order.get(index), scores.get(Math.min(index, scores.size() - 1))));
        }
        long billed = tokens(request.query()) + request.documents().stream().mapToLong(ReplayProvider::tokens).sum();
        billed = Math.max(1, Math.min(billed, fixture.ranking().tokens() * request.documents().size()));
        return new RerankResult(id, items, new Usage(billed, null, billed, null),
                new RerankMetadata(request.model(), request.topN(), elapsed(start)));
    }

    public Result embed(Request request) {
        String id = requestId();
        ReplayProfile.Embedding trace = request.textType() == TextType.QUERY ? fixture.query() : fixture.document();
        pause(trace.delayMs());
        if (embeddingNumber.incrementAndGet() % every == 0 && fault == Fault.EMBEDDING_UNAVAILABLE) {
            injected.incrementAndGet();
            throw new TextEmbeddingModel.CallFailure(true, false, "EMBEDDING_UNAVAILABLE", id, null, null, null);
        }
        var items = new ArrayList<Item>(request.texts().size());
        long billed = 0;
        for (int index = 0; index < request.texts().size(); index++) {
            String text = request.texts().get(index);
            items.add(new Item(index, vector(text, request.dimensions(), trace.vector())));
            billed += Math.max(1, Math.min(tokens(text), trace.tokens() * 8));
        }
        return new Result(id, billed, billed, items);
    }

    private static float[] vector(String text, int dimensions, List<Float> anchor) {
        float[] values = new float[dimensions];
        for (int index = 0; index < dimensions; index++) {
            values[index] = anchor.get(index % anchor.size());
        }
        for (String term : terms(text)) {
            int index = Math.floorMod(term.hashCode(), dimensions);
            values[index] += 0.015F;
        }
        double squared = 0;
        for (float value : values) {
            squared += value * (double) value;
        }
        if (squared == 0) {
            values[0] = 1;
        } else {
            double norm = Math.sqrt(squared);
            for (int index = 0; index < dimensions; index++) {
                values[index] = (float) (values[index] / norm);
            }
        }
        return values;
    }

    private static Set<String> terms(String text) {
        Set<String> terms = new TreeSet<>();
        for (String word : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (!word.isEmpty()) {
                terms.add(word);
                if (word.codePoints().anyMatch(value -> Character.UnicodeScript.of(value) == Character.UnicodeScript.HAN)) {
                    word.codePoints().forEach(value -> terms.add(Character.toString(value)));
                }
            }
        }
        return terms;
    }

    private static String citation(List<Message> messages) {
        for (Message message : messages) {
            if (message.role() == Role.USER && message.text().startsWith("<context version=")
                    && message.text().contains("<rag_context version=")) {
                var matcher = CITATION.matcher(message.text());
                if (matcher.find()) {
                    return "\n[cite:" + matcher.group(1) + "]\n";
                }
            }
        }
        return "";
    }

    private static long tokens(String text) {
        return (text.codePoints().map(code -> code < 128 ? 1 : 3).asLongStream().sum() + 2) / 3;
    }

    private String requestId() {
        return instance + requestNumber.incrementAndGet();
    }

    private void pause(int millis) {
        long delay = Math.round(millis * speed);
        if (delay == 0) {
            return;
        }
        try {
            Thread.sleep(delay);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new java.util.concurrent.CancellationException("Replay call interrupted");
        }
    }

    private static long elapsed(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }

    private static GenerationProvider.CallFailure unknown(String code, String id, Usage usage) {
        return new GenerationProvider.CallFailure(true, true, false, code, id, null, usage, null);
    }
}
