package io.github.iy88.project2.qa.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.qa.QaPorts;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RagContractsTest {
    @Test
    void inlineMediaAndImagePartsCloneBytesAndDoNotPrintThem() {
        byte[] bytes = {1, 2, 3};
        QaMediaPort.InlineMedia media = new QaMediaPort.InlineMedia(UUID.randomUUID(), null,
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "image/png", "p=1", bytes);
        bytes[0] = 9;
        assertThat(media.content()).containsExactly((byte) 1, (byte) 2, (byte) 3);
        byte[] copy = media.content();
        copy[1] = 9;
        assertThat(media.content()).containsExactly((byte) 1, (byte) 2, (byte) 3);
        assertThat(media.toString()).contains("bytes=3").doesNotContain("[1, 2, 3]");

        RagMessage.ImagePart image = new RagMessage.ImagePart(media.imageId(), null, media.materialId(),
                media.materialVersionId(), media.materialFileId(), media.mediaType(), media.locator(),
                media.content());
        byte[] imageCopy = image.content();
        imageCopy[2] = 8;
        assertThat(image.content()).containsExactly((byte) 1, (byte) 2, (byte) 3);
        assertThat(image.toString()).contains("bytes=3");
    }

    @Test
    void upperBoundCounterCountsUtf8BytesAndRequiresConfiguredImageBound() {
        Utf8UpperBoundTokenCounter counter = new Utf8UpperBoundTokenCounter(1024);
        assertThat(counter.countText("中文")).isEqualTo(new TokenCounter.Count(6,
                QaPorts.CountKind.UPPER_BOUND));
        assertThat(counter.countImage("image/png", new byte[] {1}, "p=1").tokens()).isEqualTo(1024);
        assertThat(counter.countText("a").kind()).isEqualTo(QaPorts.CountKind.UPPER_BOUND);
        assertThatThrownBy(() -> new Utf8UpperBoundTokenCounter(0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void mediaPortContractsRejectIncompleteRecords() {
        assertThatThrownBy(() -> new QaMediaPort.InlineMedia(UUID.randomUUID(), null, null, null, null,
                "text/plain", null, new byte[] {1})).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new QaMediaPort.InlineMedia(UUID.randomUUID(), null, null, null, null,
                "image/png", null, new byte[0])).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new QaMediaPort.MissingMedia(null, null, null, "MISSING"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new QaMediaPort.MissingMedia(UUID.randomUUID(), null, null, " "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RagMessage("", java.util.List.of(new RagMessage.TextPart("x"))))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
