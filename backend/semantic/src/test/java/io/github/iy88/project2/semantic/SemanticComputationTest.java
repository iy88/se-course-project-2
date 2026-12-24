package io.github.iy88.project2.semantic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort.CourseEntry;
import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort.Section;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort.Locator;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort.SourceChunk;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort.SourceManifestRef;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort.SourceManifestUnavailable;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort.SourcePage;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.json.JsonMapper;

class SemanticComputationTest {
    private final SourceManifestRef ref = new SourceManifestRef(UUID.randomUUID(), UUID.randomUUID(), 1,
            "test", "manifest", "digest", 3, 2);
    private final Locator locator = new Locator(UUID.randomUUID(), UUID.randomUUID());

    @Test
    void restoresPartialSumsAndRejectsSwitchedLostOrReplayedSource() {
        var outline = new SourceChunk("1", "COURSE_OUTLINE", locator, "fallback", List.of(0f, 1f));
        var body = new SourceChunk("2", "SECTION_BODY", locator, "doc", List.of(2f, 0f));
        var zero = new SourceChunk("3", "SECTION_BODY", locator, "zero", List.of(0f, 0f));
        var page = new SourcePage(ref, List.of(outline), "next", false);
        var json = JsonMapper.builder().build();
        var data = json.writeValueAsString(new SectionAggregation(ref).accept(page));
        var partial = json.readValue(data, SectionAggregation.class);
        assertThatThrownBy(() -> partial.accept(page)).isInstanceOf(SourceManifestUnavailable.class);
        assertThatThrownBy(() -> partial.accept(new SourcePage(ref, List.of(), null, true)))
                .isInstanceOf(SourceManifestUnavailable.class);
        var wrong = new SourceManifestRef(ref.courseId(), UUID.randomUUID(), 2, "test", "next", "other", 3, 2);
        assertThatThrownBy(() -> partial.accept(new SourcePage(wrong, List.of(body, zero), null, true)))
                .isInstanceOf(SourceManifestUnavailable.class);
        var output = partial.accept(new SourcePage(ref, List.of(body, zero), null, true)).finish(course());
        assertThat(output.nodes()).hasSize(2);
        assertThat(output.values()).allSatisfy(value -> assertThat(value.data()).containsExactly(1, 0));
    }

    @Test
    void ignoresInvalidVectorsAndUsesOutlineOnlyWhenBodyIsUnavailable() {
        var page = new SourcePage(ref, List.of(
                new SourceChunk("1", "SECTION_BODY", locator, "wrong", List.of(1f)),
                new SourceChunk("2", "SECTION_BODY", locator, "invalid", List.of(Float.NaN, 1f)),
                new SourceChunk("3", "COURSE_OUTLINE", locator, "outline", List.of(0f, 2f))), null, true);
        assertThat(new SectionAggregation(ref).accept(page).finish(course()).values())
                .allSatisfy(value -> assertThat(value.data()).containsExactly(0, 1));
        assertThat(VectorMath.normalized(new double[] {0, 0})).isNull();
        var result = VectorMath.replay(List.of(new double[] {1, 0}, new double[] {.8, .6}), .2);
        assertThat(result[0]).isCloseTo(.96, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(result[1]).isCloseTo(.12, org.assertj.core.data.Offset.offset(1e-9));
    }

    @Test
    void validatesNetworkComputeLimits() {
        var defaults = new SemanticSettings(new MockEnvironment());
        assertThat(defaults.computeThreads).isEqualTo(2);
        assertThat(defaults.blockSize).isEqualTo(128);
        assertThat(defaults.networkMemoryMb).isEqualTo(512);
        for (var key : List.of("COMPUTE_THREADS", "BLOCK_SIZE", "MEMORY_MB")) {
            for (var value : List.of("0", "1025")) {
                assertThatThrownBy(() -> new SemanticSettings(new MockEnvironment()
                        .withProperty("SEMANTIC_NETWORK_" + key, value))).isInstanceOf(IllegalArgumentException.class);
            }
        }
    }

    @Test
    void validatesWorkerConnectionTimeout() {
        var environment = new MockEnvironment();
        assertThat(new SemanticSettings(environment).mqConnectionTimeoutMs()).isEqualTo(3000);
        environment.setProperty("SEMANTIC_MQ_CONNECTION_TIMEOUT_MS", "1500");
        assertThat(new SemanticSettings(environment).mqConnectionTimeoutMs()).isEqualTo(1500);
        environment.setProperty("SEMANTIC_MQ_CONNECTION_TIMEOUT_MS", "0");
        assertThatThrownBy(() -> new SemanticSettings(environment)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void validatesTimingAndRejectsCorruptAndUnavailableCaches() {
        assertThatThrownBy(() -> new SemanticSettings(new MockEnvironment()
                .withProperty("SEMANTIC_NETWORK_WINDOW_SECONDS", "5000")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SemanticSettings(new MockEnvironment()
                .withProperty("SEMANTIC_EMA_ALPHA", "NaN"))).isInstanceOf(IllegalArgumentException.class);
        var settings = new SemanticSettings(new MockEnvironment());
        var cache = new PersonalRecommendationCache(mock(), settings, "test", JsonMapper.builder().build());
        assertThatThrownBy(() -> cache.put(null, "key", List.of())).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> cache.read(null, "key")).isInstanceOf(NullPointerException.class);
        var account = UUID.randomUUID();
        cache.put(account, "key", List.of());
        assertThat(cache.read(account, "key")).isNull();
        assertThat(cache.errors.sum()).isOne();
        assertThat(cache.misses.sum()).isOne();
    }

    private CourseEntry course() {
        return new CourseEntry(ref.courseId(), ref.contentId(), 1, "course", "", null, null, null,
                List.of(), Instant.EPOCH, List.of(new Section(locator.chapterId(), "", locator.sectionId(), "")));
    }
}
