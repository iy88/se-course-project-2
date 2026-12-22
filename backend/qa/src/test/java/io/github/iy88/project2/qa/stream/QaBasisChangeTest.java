package io.github.iy88.project2.qa.stream;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class QaBasisChangeTest {
    @Test
    void classifiesAddedRemovedReplacedUnchangedAndIgnoresUnknownMaterialIdentity() {
        UUID materialA = UUID.randomUUID();
        UUID materialB = UUID.randomUUID();
        UUID versionA = UUID.randomUUID();
        UUID versionB1 = UUID.randomUUID();
        UUID versionB2 = UUID.randomUUID();
        UUID versionC = UUID.randomUUID();
        UUID versionD = UUID.randomUUID();
        List<QaBasisEntry> previous = List.of(
                new QaBasisEntry(materialA, versionA),
                new QaBasisEntry(materialB, versionB1),
                QaBasisEntry.ofVersion(versionC));
        List<QaBasisEntry> current = List.of(
                new QaBasisEntry(materialA, versionA),
                new QaBasisEntry(materialB, versionB2),
                QaBasisEntry.ofVersion(versionD));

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
        QaBasisChange first = QaBasisChange.compare(List.of(),
                List.of(QaBasisEntry.ofVersion(version), new QaBasisEntry(material, version),
                        QaBasisEntry.ofVersion(version)));
        assertThat(first.basisChanged()).isTrue();
        assertThat(first.addedVersionIds()).containsExactly(version);
        assertThat(QaBasisChange.compare(List.of(), List.of()).basisChanged()).isFalse();
        QaBasisChange removed = QaBasisChange.compare(
                List.of(new QaBasisEntry(material, version)), List.of());
        assertThat(removed.removedVersionIds()).containsExactly(version);
        assertThat(removed.replaced()).isEmpty();
    }
}
