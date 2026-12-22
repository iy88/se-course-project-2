package io.github.iy88.project2.qa.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class QaBasisChangeTest {
    @Test
    void classifiesAddedRemovedReplacedAndUnchangedVersions() {
        UUID materialA = UUID.randomUUID();
        UUID materialB = UUID.randomUUID();
        UUID materialC = UUID.randomUUID();
        UUID materialD = UUID.randomUUID();
        UUID versionA = UUID.randomUUID();
        UUID versionB1 = UUID.randomUUID();
        UUID versionB2 = UUID.randomUUID();
        UUID versionC = UUID.randomUUID();
        UUID versionD = UUID.randomUUID();
        List<QaBasisEntry> previous = List.of(
                new QaBasisEntry(materialA, versionA),
                new QaBasisEntry(materialB, versionB1),
                new QaBasisEntry(materialC, versionC));
        List<QaBasisEntry> current = List.of(
                new QaBasisEntry(materialA, versionA),
                new QaBasisEntry(materialB, versionB2),
                new QaBasisEntry(materialD, versionD));

        QaBasisChange change = QaBasisChange.compare(previous, current);

        assertThat(change.basisChanged()).isTrue();
        assertThat(change.addedVersionIds()).containsExactly(versionB2, versionD);
        assertThat(change.removedVersionIds()).containsExactly(versionB1, versionC);
        assertThat(change.unchangedVersionIds()).containsExactly(versionA);
        assertThat(change.replaced()).containsExactly(
                new QaBasisChange.ReplacedBasis(materialB, versionB1, versionB2));
    }

    @Test
    void sameVersionSetInDifferentOrderIsUnchanged() {
        UUID material = UUID.randomUUID();
        UUID versionOne = UUID.randomUUID();
        UUID versionTwo = UUID.randomUUID();
        QaBasisChange change = QaBasisChange.compare(
                List.of(new QaBasisEntry(material, versionOne),
                        new QaBasisEntry(material, versionTwo)),
                List.of(new QaBasisEntry(material, versionTwo),
                        new QaBasisEntry(material, versionOne)));
        assertThat(change.basisChanged()).isFalse();
        assertThat(change.addedVersionIds()).isEmpty();
        assertThat(change.removedVersionIds()).isEmpty();
        assertThat(change.replaced()).isEmpty();
        assertThat(change.unchangedVersionIds()).containsExactly(versionTwo, versionOne);
    }

    @Test
    void emptyBasesAndDuplicatesAreHandledDeterministically() {
        UUID material = UUID.randomUUID();
        UUID version = UUID.randomUUID();
        QaBasisEntry entry = new QaBasisEntry(material, version);
        QaBasisChange first = QaBasisChange.compare(List.of(),
                List.of(entry, entry));
        assertThat(first.basisChanged()).isTrue();
        assertThat(first.addedVersionIds()).containsExactly(version);
        assertThat(QaBasisChange.compare(List.of(), List.of()).basisChanged()).isFalse();
        QaBasisChange removed = QaBasisChange.compare(
                List.of(new QaBasisEntry(material, version)), List.of());
        assertThat(removed.removedVersionIds()).containsExactly(version);
        assertThat(removed.replaced()).isEmpty();
    }

    @Test
    void basisRequiresMaterialAndVersionIds() {
        assertThatThrownBy(() -> new QaBasisEntry(null, UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new QaBasisEntry(UUID.randomUUID(), null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
