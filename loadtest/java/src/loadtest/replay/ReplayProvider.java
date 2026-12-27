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
    private final ReplayProfile fixture;
    private final ProviderCapabilities capabilities;
    private final String instance = "replay-" + UUID.randomUUID() + "-";
    private final AtomicLong requestNumber = new AtomicLong();

    public static ReplayProvider fromClasspath(String model) {
        return new ReplayProvider(ReplayProfile.load(), model);
    }

    private ReplayProvider(ReplayProfile fixture, String model) {
        this.fixture = fixture;
        this.capabilities = new ProviderCapabilities(Set.of(model), Set.of(model));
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

    private static void pause(int millis) {
        if (millis == 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new java.util.concurrent.CancellationException("Replay call interrupted");
        }
    }

    private static long elapsed(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}
