package io.github.iy88.project2.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** Explicit opt-in only. Each test sends one synthetic request to the configured provider. */
@EnabledIfSystemProperty(named = "qa.live.config", matches = ".+")
class DashScopeLiveIT {
    private static final String QUERY = "示例课程的教室在哪里？";
    private static final String SOURCE = "示例课程的教室是青松楼302室。";
    private static final Properties CONFIG = new Properties();
    private static GenerationProvider provider;

    @BeforeAll
    static void configure() throws IOException {
        try (var reader = Files.newBufferedReader(Path.of(System.getProperty("qa.live.config")))) {
            CONFIG.load(reader);
        }
        provider = new DashScopeGenerationProvider(setting("DASHSCOPE_BASE_URL"),
                setting("DASHSCOPE_API_KEY"), 30000);
    }

    private static String setting(String name) {
        String value = CONFIG.getProperty(name, "").strip();
        if (value.isEmpty()) {
            throw new IllegalStateException("Missing live setting " + name);
        }
        return value;
    }

    @Test
    void queryEmbedding() {
        var embedding = new DashScopeTextEmbeddingModel(setting("DASHSCOPE_BASE_URL"),
                setting("DASHSCOPE_API_KEY"), 30000);
        int dimensions = Integer.parseInt(setting("EMBEDDING_DIMENSIONS"));
        var result = embedding.embed(new TextEmbeddingModel.Request(List.of(QUERY),
                TextEmbeddingModel.TextType.QUERY, setting("DASHSCOPE_EMBEDDING_MODEL"), dimensions));
        System.out.printf("QA_LIVE embedding prompt=%s total=%s%n", result.promptTokens(), result.totalTokens());
        assertEquals(dimensions, result.items().getFirst().vector().length);
        assertTrue(result.totalTokens() != null && result.totalTokens() > 0);
    }

    @Test
    void rerank() {
        var result = provider.rerank(new GenerationProvider.RerankRequest(setting("DASHSCOPE_RERANKER_MODEL"),
                QUERY, List.of("本周气温回升。", SOURCE), 2));
        System.out.println("QA_LIVE rerank " + result.usage());
        assertEquals(1, result.items().getFirst().index());
        assertTrue(result.usage().totalTokens() != null && result.usage().totalTokens() > 0);
    }

    @Test
    void text() {
        checkGeneration(SOURCE + QUERY + "只引用原文中的地点。", List.of(), "青松楼302室");
    }

    @Test
    void image() throws IOException {
        var image = new BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB);
        for (int row = 0; row < image.getHeight(); row++) {
            for (int col = 0; col < image.getWidth(); col++) {
                image.setRGB(col, row, 0xff0000);
            }
        }
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        checkGeneration("图像是什么颜色？只回答一个汉字。", List.of(
                new GenerationProvider.Image("image/png", bytes.toByteArray())), "红");
    }

    private static void checkGeneration(String text, List<GenerationProvider.Image> images, String expected) {
        var message = new GenerationProvider.Message(GenerationProvider.Role.USER, text, images);
        var request = new GenerationProvider.GenerationRequest(List.of(message), setting("DASHSCOPE_GENERAL_MODEL"),
                64, null, null, false);
        var result = provider.stream(request, ignored -> { });
        long bound = text.getBytes(StandardCharsets.UTF_8).length;
        String configured = CONFIG.getProperty("LLM_VERIFIED_IMAGE_TOKEN_BOUND", "").strip();
        if (!images.isEmpty() && !configured.isBlank()) {
            bound += Long.parseLong(configured);
        }
        System.out.printf("QA_LIVE images=%d usage=%s bound=%s%n", images.size(), result.usage(),
                !images.isEmpty() && configured.isBlank() ? "unset" : Long.toString(bound));
        assertTrue(result.text().contains(expected));
        assertTrue(result.usage().outputTokens() > 0);
        assertTrue(images.isEmpty() || !configured.isBlank(), "Missing verified image token bound");
        assertTrue(result.usage().inputTokens() <= bound);
    }
}
