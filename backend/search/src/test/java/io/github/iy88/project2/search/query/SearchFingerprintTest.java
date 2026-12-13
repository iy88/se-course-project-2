package io.github.iy88.project2.search.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SearchFingerprintTest {
    private static final UUID CATEGORY = UUID.randomUUID();
    private static final UUID TAG_ONE = UUID.randomUUID();
    private static final UUID TAG_TWO = UUID.randomUUID();

    @Test
    void normalizesTheQueryAndTagOrderIntoOneStableDigest() {
        String first = SearchFingerprint.of(CATEGORY, List.of(TAG_TWO, TAG_ONE, TAG_ONE), "  图   像 ", false);
        String second = SearchFingerprint.of(CATEGORY, List.of(TAG_ONE, TAG_TWO), "图 像", false);

        assertThat(first).isEqualTo(second).hasSize(64);
        assertThat(SearchFingerprint.of(null, null, "图 像", false)).isNotEqualTo(first);
    }

    @Test
    void keepsCategoryAudienceAndKeywordInSeparateScopes() {
        String base = SearchFingerprint.of(CATEGORY, List.of(TAG_ONE), "图", false);

        assertThat(SearchFingerprint.of(null, List.of(TAG_ONE), "图", false)).isNotEqualTo(base);
        assertThat(SearchFingerprint.of(CATEGORY, List.of(TAG_TWO), "图", false)).isNotEqualTo(base);
        assertThat(SearchFingerprint.of(CATEGORY, List.of(TAG_ONE), "图", true)).isNotEqualTo(base);
        assertThat(SearchFingerprint.of(CATEGORY, List.of(TAG_ONE), "图 书", false)).isNotEqualTo(base);
    }
}
