package io.github.iy88.project2.maintenance.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
    void replaysCompleteCallsWithNoDeploymentCredentialsOrUpperBounds() throws Exception {
        var capture = DemoModelCapture.load();
        assertThat(capture.records()).doesNotContain("https://", "oss://", "base64,", "Bearer ",
                "provider_request_id", "provider_permit_ref", "UPPER_BOUND", "@example.test");
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        var data = json.readTree(capture.records());
        assertThat(data.required("qa_session").size()).isEqualTo(5);
        assertThat(data.required("qa_title_task").size()).isEqualTo(5);
        assertThat(data.required("qa_llm_call").size()).isEqualTo(23);
        assertThat(data.required("model_completion_receipt").size()).isEqualTo(8);
        assertThat(data.required("account_llm_budget_reservation").size()).isEqualTo(36);
        assertThat(data.required("model_attempt").size()).isEqualTo(90);
        for (var attempt : data.required("model_attempt")) {
            assertThat(attempt.required("outcome").asString()).isEqualTo("SUCCEEDED");
            assertThat(attempt.required("tokens_in").isNumber()).isTrue();
            if ("GENERATION".equals(attempt.required("operation").asString())) {
                assertThat(attempt.required("tokens_out").isNumber()).isTrue();
                assertThat(attempt.required("cache_hit_input_tokens").isNumber()).isTrue();
            }
        }
        assertThat(json.readTree(capture.vectors()).size()).isEqualTo(239);
    }

    @Test
    void incompleteUsageOrBusinessRecordsStopReplayBeforeInsert() throws Exception {
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        var data = json.readTree(DemoModelCapture.load().records());
        DemoModelCapture.validate(data);
        for (String table : List.of("model_attempt", "qa_llm_call", "qa_llm_call_input",
                "model_completion_receipt", "account_llm_budget_reservation", "qa_stream_event")) {
            var copy = data.deepCopy();
            ((tools.jackson.databind.node.ArrayNode) copy.required(table)).remove(0);
            assertThatThrownBy(() -> DemoModelCapture.validate(copy)).isInstanceOf(IllegalStateException.class);
        }
        for (var attempt : data.required("model_attempt")) {
            var row = (tools.jackson.databind.node.ObjectNode) attempt;
            var original = row.remove("tokens_in");
            assertThatThrownBy(() -> DemoModelCapture.validate(data))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("tokens_in");
            row.set("tokens_in", original);
        }
    }

    @Test
    void requiresReasoningReceiptsForThinkingAnswersBeforeReplay() throws Exception {
        var data = tools.jackson.databind.json.JsonMapper.builder().build()
                .readTree(DemoModelCapture.load().records());
        var attempt = (tools.jackson.databind.node.ObjectNode) data.required("model_attempt").valueStream()
                .filter(row -> row.required("reasoning_tokens").isNumber()).findFirst().orElseThrow();
        attempt.putNull("reasoning_tokens");
        assertThatThrownBy(() -> DemoModelCapture.validate(data)).hasMessageContaining("reasoning_tokens");
        attempt.put("reasoning_tokens", attempt.required("tokens_out").asLong() + 1);
        assertThatThrownBy(() -> DemoModelCapture.validate(data)).hasMessageContaining("reasoning_tokens");
    }

    @Test
    void rejectsChangedMediaAndMessageOrderInFollowUp() throws Exception {
        var data = tools.jackson.databind.json.JsonMapper.builder().build()
                .readTree(DemoModelCapture.load().records());
        var row = (tools.jackson.databind.node.ObjectNode) data.required("qa_llm_call_input_object").get(0);
        row.put("content_offset", 10000);
        assertThatThrownBy(() -> DemoModelCapture.validate(data)).hasMessageContaining("media prefix");
        var input = matching(data, "qa_llm_call_input", "call_id", row.required("call_id").asString());
        ((tools.jackson.databind.node.ObjectNode) input).put("message_id", "different");
        assertThatThrownBy(() -> DemoModelCapture.validate(data)).hasMessageContaining("generation prefix");
    }

    private static tools.jackson.databind.JsonNode matching(tools.jackson.databind.JsonNode data,
            String table, String column, String id) {
        return data.required(table).valueStream().filter(row -> id.equals(row.path(column).asString("")))
                .findFirst().orElseThrow();
    }

    @Test
    void capturedTerminalEventsMatchBothTheGenerationReceiptAndTheFullTurn() throws Exception {
        var data = tools.jackson.databind.json.JsonMapper.builder().build()
                .readTree(DemoModelCapture.load().records());
        int completed = 0;
        for (var event : data.required("qa_stream_event")) {
            if (!"completed".equals(event.required("event_type").asString())) {
                continue;
            }
            var payload = event.required("payload");
            var context = payload.required("contextUsage");
            var usage = payload.required("queryTokenUsage");
            Long retained = null;
            long inputs = 0;
            long outputs = 0;
            long hits = 0;
            for (var call : data.required("model_attempt")) {
                String purpose = call.required("purpose").asString();
                if (!event.required("answer_version_id").equals(call.required("answer_version_id"))
                        || "QA_TITLE".equals(purpose)) {
                    continue;
                }
                long tokens = call.required("tokens_in").asLong();
                inputs += tokens;
                if ("QA_GENERATION".equals(purpose)) {
                    String id = event.required("answer_version_id").asString();
                    assertThat(matching(data, "qa_llm_message", "message_id", id).required("content").asString())
                            .isNotBlank();
                    var task = matching(data, "qa_generation", "answer_version_id", id);
                    long total = call.required("total_tokens").asLong();
                    boolean off = "OFF".equals(task.required("effective_thinking_level").asString());
                    retained = off ? total : total - call.required("reasoning_tokens").asLong();
                }
                if ("GENERATION".equals(call.required("operation").asString())) {
                    outputs += call.required("tokens_out").asLong();
                    hits += call.required("cache_hit_input_tokens").asLong();
                }
            }
            assertThat(context.required("countKind").asString()).isEqualTo("EXACT");
            assertThat(context.required("usedInputTokens").asLong()).isEqualTo(retained);
            assertThat(usage.required("inputTokens").asLong()).isEqualTo(inputs);
            assertThat(usage.required("outputTokens").asLong()).isEqualTo(outputs);
            assertThat(usage.required("cacheHitInputTokens").asLong()).isEqualTo(hits);
            completed++;
        }
        assertThat(completed).isEqualTo(8);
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
