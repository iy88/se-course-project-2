package io.github.iy88.project2.maintenance.database;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.maintenance.config.DatabaseSettings;
import io.github.iy88.project2.maintenance.config.ExternalSettings;
import io.github.iy88.project2.material.extraction.DefaultMaterialTextExtractor;
import io.github.iy88.project2.material.extraction.MaterialExtractionLimits;
import java.io.ByteArrayInputStream;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class DemoQaSeedTest {
    private static final MaterialExtractionLimits LIMITS =
            new MaterialExtractionLimits(104_857_600L, 268_435_456L, List.of());

    @Test
    void replaysPackagedAnswersUsingLogicalSourcesOnly() throws Exception {
        var samples = DemoQaAssets.readResponses();
        assertThat(samples.regen().question()).isEqualTo(samples.guide().question());
        assertThat(samples.regen().answer()).isNotEqualTo(samples.guide().answer());
        assertThat(samples.section().sources()).extracting(DemoQaAssets.Source::file)
                .containsExactly("guide.pdf", "curve.png");
        assertThat(samples.edit().sources()).extracting(DemoQaAssets.Source::unitRef)
                .containsExactly("p=1", "sheet=1&cell=B5", "sheet=1&cell=C5");
        for (var sample : List.of(samples.section(), samples.guide(), samples.regen(), samples.edit(),
                samples.archived(), samples.field5(), samples.field0())) {
            assertThat(sample.question()).isNotBlank();
            assertThat(sample.answer()).isNotBlank().doesNotContain("https://", "oss://", "base64,", "Bearer ");
        }
    }

    @Test
    void replaysOneTitlePerOriginalQuestionIncludingArchivedAndQuotaExhaustedSessions() throws Exception {
        var samples = DemoQaAssets.readResponses();
        assertThat(List.of(samples.section(), samples.guide(), samples.archived(), samples.field5(), samples.field0()))
                .extracting(DemoQaAssets.Response::generatedTitle)
                .doesNotHaveDuplicates().allSatisfy(title -> assertThat(title).isNotBlank());
        assertThat(samples.regen().generatedTitle()).isNull();
        assertThat(samples.edit().generatedTitle()).isNull();
    }

    @Test
    void preparesRealOpenableDemoAttachmentsAndSeparatesInvalidMetadata() throws Exception {
        var properties = new Properties();
        properties.setProperty("OSS_PREFIX", "test/demo");
        var settings = new DatabaseSettings("jdbc:postgresql://127.0.0.1:1/demo", "seed", "unused", "dev",
                "owner", "unused-owner", "topology", Duration.ofDays(1));
        var ctx = new DemoContext(settings, new ExternalSettings(properties), UUID.randomUUID());

        DemoQaSeed.Prepared prepared = DemoQaSeed.prepare(ctx);

        assertThat(prepared.attachments()).hasSize(4);
        assertThat(prepared.uploads()).hasSize(3);
        assertThat(prepared.uploads().stream().map(DemoQaSeed.UploadAsset::objectKey).toList())
                .doesNotHaveDuplicates();
        assertThat(prepared.uploads().stream().map(DemoQaSeed.UploadAsset::objectId).toList())
                .doesNotContain(attachment(prepared, DemoQaSeed.ATTACHMENT_MISSING_KEY).objectId());

        DemoQaSeed.AttachmentSpec pdf = attachment(prepared, DemoQaSeed.ATTACHMENT_PDF_KEY);
        DemoQaSeed.AttachmentSpec image = attachment(prepared, DemoQaSeed.ATTACHMENT_IMAGE_KEY);
        DemoQaSeed.AttachmentSpec expired = attachment(prepared, DemoQaSeed.ATTACHMENT_EXPIRED_KEY);
        DemoQaSeed.AttachmentSpec missing = attachment(prepared, DemoQaSeed.ATTACHMENT_MISSING_KEY);

        assertThat(pdf.mediaType()).isEqualTo("application/pdf");
        assertThat(image.mediaType()).isEqualTo("image/png");
        assertThat(pdf.expiresAt()).isNull();
        assertThat(image.expiresAt()).isNull();
        assertThat(expired.expiresAt()).isBefore(ctx.now);
        var ossExpiry = ctx.now.plus(Duration.ofDays(7));
        assertThat(pdf.withExpiry(ossExpiry).expiresAt()).isEqualTo(ossExpiry);
        assertThat(image.withExpiry(ossExpiry).expiresAt()).isEqualTo(ossExpiry);
        assertThat(pdf.withExpiry(null)).isSameAs(pdf);
        assertThat(expired.withExpiry(ossExpiry)).isSameAs(expired);
        assertThat(missing.withExpiry(ossExpiry)).isSameAs(missing);
        assertThat(missing.missingObject()).isTrue();
        assertThat(missing.objectState()).isEqualTo("DELETED");
        assertThat(missing.uploaded()).isFalse();
        assertThat(pdf.segments()).isNotEmpty();
        assertThat(image.segments()).hasSize(1);
        assertThat(image.segments().getFirst().unitType()).isEqualTo("FILE_NAME");
        assertThat(image.segments().getFirst().unitRef())
                .isEqualTo("file=" + DemoQaSeed.ATTACHMENT_IMAGE_FILENAME);
        assertThat(expired.segments()).isEmpty();
        assertThat(missing.segments()).isEmpty();

        for (DemoQaSeed.AttachmentSpec spec : prepared.attachments()) {
            assertThat(spec.objectKey()).isEqualTo("test/demo/qa/attachment/original/" + spec.objectId());
            if (spec.expiresAt() != null) {
                assertThat(spec.storedAt()).isBefore(spec.expiresAt());
            }
            assertThat(spec.checksum()).matches("[0-9a-f]{64}");
        }
        for (DemoQaSeed.UploadAsset upload : prepared.uploads()) {
            assertThat(upload.objectKey()).endsWith("/" + upload.objectId());
            assertThat(upload.content()).isNotEmpty();
        }

        byte[] pdfBytes = upload(prepared, DemoQaSeed.ATTACHMENT_PDF_KEY).content();
        assertThat(new String(pdfBytes, 0, 5)).isEqualTo("%PDF-");
        assertThat(new String(pdfBytes)).contains("%%EOF");
        var extracted = new DefaultMaterialTextExtractor(LIMITS).extract(
                DemoQaSeed.ATTACHMENT_PDF_FILENAME, DemoQaSeed.PDF_MEDIA_TYPE, pdfBytes);
        assertThat(extracted.units()).isNotEmpty();
        assertThat(extracted.units().stream().anyMatch(unit ->
                unit.text() != null && unit.text().contains("Campus Heat Island Demo Notes"))).isTrue();

        byte[] pngBytes = upload(prepared, DemoQaSeed.ATTACHMENT_IMAGE_KEY).content();
        try (var input = new ByteArrayInputStream(pngBytes)) {
            var decoded = ImageIO.read(input);
            assertThat(decoded).isNotNull();
            assertThat(decoded.getWidth()).isEqualTo(640);
            assertThat(decoded.getHeight()).isEqualTo(360);
        }
    }

    @Test
    void evidenceFingerprintIsStableSortedAndDomainShaped() {
        UUID target = UUID.randomUUID();
        UUID question = UUID.randomUUID();
        UUID answer = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        String forward = DemoQaSeed.qaEvidenceFingerprint("answer", target, question, answer,
                List.of(first, second), List.of(second, first));
        String reversed = DemoQaSeed.qaEvidenceFingerprint("answer", target, question, answer,
                List.of(second, first, first), List.of(first, second));
        assertThat(forward).isEqualTo(reversed).matches("[0-9a-f]{64}");
        assertThat(DemoQaSeed.qaEvidenceFingerprint("citation", first, question, answer,
                List.of(first), List.of(first))).isNotEqualTo(forward);
    }

    private static DemoQaSeed.AttachmentSpec attachment(DemoQaSeed.Prepared prepared, String key) {
        return prepared.attachments().stream().filter(spec -> spec.key().equals(key)).findFirst().orElseThrow();
    }

    private static DemoQaSeed.UploadAsset upload(DemoQaSeed.Prepared prepared, String key) {
        UUID objectId = attachment(prepared, key).objectId();
        return prepared.uploads().stream().filter(upload -> upload.objectId().equals(objectId))
                .findFirst().orElseThrow();
    }
}
