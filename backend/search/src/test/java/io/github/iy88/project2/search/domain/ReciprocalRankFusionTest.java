package io.github.iy88.project2.search.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReciprocalRankFusionTest {
    @Test
    void fusesRanksAndKeepsOneEntryForTheSameCourse() {
        var a = new Item("a", 1);
        var aSecondSlice = new Item("a", 2);
        var b = new Item("b", 3);
        var fused = ReciprocalRankFusion.fuse(List.of(List.of(a, aSecondSlice, b), List.of(aSecondSlice, b)),
                Item::key, Comparator.comparing(Item::key), 60);
        assertThat(fused).extracting(item -> item.item().key()).containsExactly("a", "b");
        assertThat(fused.getFirst().score()).isGreaterThan(fused.getLast().score());
    }

    @Test
    void usesTheStableTieBreakForEqualRanks() {
        var b = new Item("b", 1);
        var a = new Item("a", 1);
        var fused = ReciprocalRankFusion.fuse(List.of(List.of(b), List.of(a)), Item::key,
                Comparator.comparing(Item::key), 60);
        assertThat(fused).extracting(item -> item.item().key()).containsExactly("a", "b");
    }

    private record Item(String key, int slice) { }
}
