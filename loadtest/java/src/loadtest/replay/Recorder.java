package loadtest.replay;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import com.google.gson.JsonParser;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.GenerationRequest;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.Message;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.RerankRequest;
import io.github.iy88.project2.llm.DashScopeGenerationProvider;
import io.github.iy88.project2.llm.DashScopeTextEmbeddingModel;
import io.github.iy88.project2.llm.TextEmbeddingModel;
import io.github.iy88.project2.qa.rag.RetrievalPlanParser;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.slf4j.LoggerFactory;

/** Records six bounded provider calls with fixed public inputs. Run only when real calls are intended. */
public final class Recorder {
    private static final Pattern PRIVATE_OUTPUT = Pattern.compile(
            "(?i)[a-z][a-z0-9+.-]*://|www\\.|[\\w.+-]+@[\\w.-]+|\\[cite:|<[^>]*>|"
            + "(?:api[-_ ]?key|access[-_ ]?token|authorization|bearer|password|secret|密码|密钥|令牌)|"
            + "[a-z0-9_+/=-]{24,}");
    static final String QUESTION = "如何测量校园不同地面的温度差？";
    static final String PRIMARY_DOCUMENT = "校园微气候调查：比较草地、沥青和混凝土的表面温度。";
    static final String CONTROL_DOCUMENT = "对照测量时保持仪器高度、时段、光照条件和测点数量一致。";
    static final String ANSWER = """
            选择校园里的草地、沥青路面和混凝土广场作为测区。每种地面选三个测点，记录地面材质、是否有遮阴以及周围植被情况。

            使用同一支红外测温仪，在相近的时段采集数据。保持测量距离和角度一致，每个测点重复测量三次，记录读数和测量时间。晴天与阴天的数据分开整理。

            先计算每类地面的平均表面温度，再比较同一时段的温差。绘制温度随时间变化的折线图，并在结论中说明天气、遮阴和测量误差可能带来的影响。""";
    static final String PLAN = """
            {"subqueries":[{"query":"校园微气候 地面温度测量","facts":["不同地面温度的对照测量方法"]}]}""";
    static final String TITLE = "校园地面温差调查";

    private Recorder() {
    }

    public static void main(String[] args) {
        if (args.length != 2) {
            System.err.println("Usage: loadtest.replay.Recorder <backend/.env.dev> <output-directory>");
            System.exit(2);
        }
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        root.setLevel(Level.OFF);
        // Suppress SDK stdout/stderr in case provider errors include request configuration.
        PrintStream report = System.err;
        var discard = new PrintStream(java.io.OutputStream.nullOutputStream());
        System.setOut(discard);
        System.setErr(discard);
        String[] phase = {"configuration"};
        try {
            Path configuration = Path.of(args[0]).toRealPath();
            if (!configuration.getFileName().toString().equals(".env.dev")) {
                throw new IllegalArgumentException("Expected .env.dev");
            }
            Path output = Path.of(args[1]).resolve("profile.json");
            Path manifest = output.resolveSibling("provenance.json");
            if (Files.exists(output) || Files.exists(manifest)) {
                throw new IOException("Output already exists");
            }
            Properties settings = new Properties();
            try (var reader = Files.newBufferedReader(configuration, StandardCharsets.UTF_8)) {
                settings.load(reader);
            }
            if (!"dev".equals(required(settings, "APP_ENV"))) {
                throw new IllegalArgumentException("Expected APP_ENV=dev");
            }
            String endpoint = required(settings, "DASHSCOPE_BASE_URL");
            String key = required(settings, "DASHSCOPE_API_KEY");
            String model = modelName(settings, "DASHSCOPE_GENERAL_MODEL");
            String rerankModel = modelName(settings, "DASHSCOPE_RERANKER_MODEL");
            String embeddingModel = modelName(settings, "DASHSCOPE_EMBEDDING_MODEL");
            int dimensions = Integer.parseInt(required(settings, "EMBEDDING_DIMENSIONS"));
            if (dimensions < 1 || dimensions > 4096) {
                throw new IllegalArgumentException("Unsupported embedding dimensions");
            }
            var profile = record(new DashScopeGenerationProvider(endpoint, key, 30_000, 10_000, 30_000, 20_000),
                    new StreamCapture(endpoint, key)::capture, new DashScopeTextEmbeddingModel(endpoint, key, 20_000), model, rerankModel,
                    embeddingModel, dimensions, operation -> {
                        phase[0] = operation;
                        report.println("Recording " + operation);
                    });
            phase[0] = "fixture write";
            String fixtureJson = ReplayProfile.JSON.toJson(profile) + "\n";
            String provenanceJson = ReplayProfile.JSON.toJson(Provenance.from(profile, model, rerankModel,
                    embeddingModel, dimensions)) + "\n";
            if (fixtureJson.contains(key) || provenanceJson.contains(key)) {
                throw new IllegalArgumentException("Invalid recorder output");
            }
            Files.createDirectories(output.getParent());
            write(manifest, provenanceJson);
            try {
                write(output, fixtureJson);
            } catch (IOException failure) {
                Files.deleteIfExists(manifest);
                throw failure;
            }
            report.println("Recorded six successful calls to profile.json and provenance.json");
            System.exit(0);
        } catch (Exception failure) {
            String code = failure instanceof GenerationProvider.CallFailure generation
                    ? generation.errorCode() : failure instanceof TextEmbeddingModel.CallFailure embedding
                    ? embedding.errorCode() : failure.getClass().getSimpleName();
            report.println("Recorder stopped at " + phase[0] + " (" + safeCode(code) + ")");
            System.exit(1);
        }
    }

    static ReplayProfile record(GenerationProvider generation, Function<GenerationRequest, ReplayProfile.Stream> capture,
            TextEmbeddingModel embeddings,
            String model, String rerankModel, String embeddingModel, int dimensions, Consumer<String> report) {
        report.accept("answer");
        ReplayProfile.Stream answer = stream(capture, model, List.of(
                Message.system("你是学习辅导老师。使用所给公开材料回答问题，写三段简短的中文说明。"
                        + "直接输出纯文本回答，不要链接、引用标记、标题或代码块。"),
                Message.user("公开材料：\n" + PRIMARY_DOCUMENT + "\n" + CONTROL_DOCUMENT + "\n\n问题：" + QUESTION)),
                384, Recorder::safeAnswer);
        report.accept("plan");
        ReplayProfile.Stream plan = stream(capture, model, copyMessages(PLAN), 128,
                text -> matches(text, PLAN, true) && !RetrievalPlanParser.parse(text, QUESTION, 4).fallback());
        report.accept("title");
        ReplayProfile.Stream title = stream(capture, model, copyMessages(TITLE), 32,
                text -> matches(text, TITLE, false));
        report.accept("rerank");
        ReplayProfile.Ranking ranking = rank(generation, rerankModel);
        report.accept("document embedding");
        ReplayProfile.Embedding document = embed(embeddings, embeddingModel, dimensions,
                TextEmbeddingModel.TextType.DOCUMENT, PRIMARY_DOCUMENT);
        report.accept("query embedding");
        ReplayProfile.Embedding query = embed(embeddings, embeddingModel, dimensions,
                TextEmbeddingModel.TextType.QUERY, QUESTION);
        return new ReplayProfile(2, answer, plan, title, ranking, document, query);
    }

    private static List<Message> copyMessages(String expected) {
        return List.of(Message.system("Copy the user's public example verbatim. Output the example only, with no preface or code fence."),
                Message.user(expected));
    }

    private static boolean safeAnswer(String actual) {
        String text = actual.strip();
        return text.length() >= 80 && text.length() <= 1_500
                && text.codePoints().anyMatch(value -> Character.UnicodeScript.of(value) == Character.UnicodeScript.HAN)
                && text.codePoints().noneMatch(value -> Character.isISOControl(value) && value != '\n'
                        && value != '\t' && value != '\r')
                && !PRIVATE_OUTPUT.matcher(text).find();
    }

    private static ReplayProfile.Stream stream(Function<GenerationRequest, ReplayProfile.Stream> capture,
            String model, List<Message> messages, int maxTokens, Predicate<String> validate) {
        var trace = capture.apply(new GenerationRequest(messages, model, maxTokens, null, null, false));
        String joined = trace.chunks().stream().map(ReplayProfile.Chunk::text).reduce("", String::concat);
        if (!validate.test(joined)) throw new IllegalArgumentException("Unexpected generation fixture result");
        return trace;
    }

    private static boolean matches(String actual, String expected, boolean json) {
        if (actual.strip().equals(expected)) {
            return true;
        }
        // Keep only JSON with the fixed public values and a whitespace-only representation change.
        return json && actual.matches("[\\p{L}\\\"{}\\[\\]:, \\t\\r\\n]+")
                && actual.replaceAll("\\s", "").equals(expected.replaceAll("\\s", ""))
                && JsonParser.parseString(expected).equals(JsonParser.parseString(actual));
    }

    private static ReplayProfile.Ranking rank(GenerationProvider provider, String model) {
        long start = System.nanoTime();
        var result = provider.rerank(new RerankRequest(model, QUESTION, List.of(
                PRIMARY_DOCUMENT, CONTROL_DOCUMENT, "图书馆借阅通知"), 3));
        int delay = elapsed(start, System.nanoTime());
        var indices = new HashSet<Integer>();
        if (!validId(result.providerRequestId()) || result.items().size() != 3
                || result.items().stream().anyMatch(item -> item.index() >= 3 || !indices.add(item.index()))) {
            throw new IllegalArgumentException("Unexpected ranking fixture result");
        }
        List<Double> scores = result.items().stream().map(GenerationProvider.RerankItem::relevanceScore)
                .sorted(Comparator.reverseOrder()).toList();
        return new ReplayProfile.Ranking(delay, positive(result.usage().totalTokens()), scores);
    }

    private static ReplayProfile.Embedding embed(TextEmbeddingModel model, String name, int dimensions,
            TextEmbeddingModel.TextType type, String text) {
        long start = System.nanoTime();
        var result = model.embed(new TextEmbeddingModel.Request(List.of(text), type, name, dimensions));
        int delay = elapsed(start, System.nanoTime());
        if (!validId(result.requestId()) || result.items().size() != 1 || result.items().getFirst().index() != 0) {
            throw new IllegalArgumentException("Unexpected embedding fixture result");
        }
        float[] values = result.items().getFirst().vector();
        if (values.length != dimensions) {
            throw new IllegalArgumentException("Unexpected embedding dimensions");
        }
        List<Float> vector = new ArrayList<>(values.length);
        for (float value : values) {
            vector.add(value);
        }
        return new ReplayProfile.Embedding(delay, positive(result.totalTokens()), vector);
    }

    private record RecordedUsage(String operation, String model, Long inputTokens, Long outputTokens,
            long totalTokens) {
        static RecordedUsage stream(String operation, String model, ReplayProfile.Stream stream) {
            return new RecordedUsage(operation, model, stream.usage().inputTokens(), stream.usage().outputTokens(),
                    stream.usage().totalTokens());
        }
    }

    private record Provenance(String source, String recordedUtc, int calls, int embeddingDimensions,
            List<RecordedUsage> usage) {
        static Provenance from(ReplayProfile profile, String generation, String rank, String embedding,
                int dimensions) {
            return new Provenance("dashscope/fixed-public-campus-microclimate", Instant.now().toString(), 6, dimensions, List.of(
                    RecordedUsage.stream("answer", generation, profile.answer()),
                    RecordedUsage.stream("plan", generation, profile.plan()),
                    RecordedUsage.stream("title", generation, profile.title()),
                    new RecordedUsage("rerank", rank, profile.ranking().tokens(), null, profile.ranking().tokens()),
                    new RecordedUsage("document_embedding", embedding, null, null, profile.document().tokens()),
                    new RecordedUsage("query_embedding", embedding, null, null, profile.query().tokens())));
        }
    }

    private static String modelName(Properties settings, String key) {
        String model = required(settings, key);
        if (!model.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
            throw new IllegalArgumentException("Invalid recorder model name");
        }
        return model;
    }

    private static void write(Path output, String content) throws IOException {
        Files.writeString(output, content, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    private static boolean validId(String value) {
        return value != null && !value.isBlank();
    }

    private static long positive(Long value) {
        if (value == null || value < 1) {
            throw new IllegalArgumentException("Missing provider usage");
        }
        return value;
    }

    private static int elapsed(long start, long end) {
        return Math.toIntExact((end - start) / 1_000_000);
    }

    private static String required(Properties settings, String key) {
        String value = settings.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing required recorder setting");
        }
        return value;
    }

    private static String safeCode(String code) {
        // SDK-derived codes can include provider-controlled text, so expose only known constant classes.
        return switch (code) {
            case "GENERATION_AUTHENTICATION", "GENERATION_RATE_LIMITED", "RERANK_AUTHENTICATION",
                    "RERANK_RATE_LIMITED", "EMBEDDING_AUTHENTICATION", "EMBEDDING_UNAVAILABLE",
                    "IllegalArgumentException", "IOException" -> code;
            default -> "CALL_FAILED";
        };
    }
}
