package io.github.iy88.project2.qa.rag;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** One model message with text or inline image bytes only; no OSS URL or object key is carried. */
public record RagMessage(String role, List<Part> parts, Kind kind) {
    /** Local trace metadata, never serialized into the provider prompt. */
    public enum Kind { ORIGINAL, APPLICATION_CONTEXT, ATTACHMENT_ONLY }

    public RagMessage(String role, List<Part> parts) {
        this(role, parts, Kind.ORIGINAL);
    }

    public sealed interface Part permits TextPart, ImagePart {
    }

    public record TextPart(String text) implements Part {
        public TextPart {
            if (text == null) {
                throw new IllegalArgumentException("A text part requires text");
            }
        }
    }

    public record ImagePart(UUID imageId, UUID objectId, UUID attachmentId, UUID materialId,
            UUID materialVersionId, UUID materialFileId, String mediaType, String locator,
            byte[] content) implements Part {
        public ImagePart {
            if (imageId == null) {
                throw new IllegalArgumentException("An image part requires an image ID");
            }
            if (mediaType == null || !mediaType.toLowerCase().startsWith("image/")) {
                throw new IllegalArgumentException("An image part requires an image media type");
            }
            if (content == null || content.length == 0) {
                throw new IllegalArgumentException("An image part requires inline image bytes");
            }
            content = content.clone();
        }

        @Override
        public byte[] content() {
            return content.clone();
        }

        @Override
        public String toString() {
            return "ImagePart[imageId=" + imageId + ", mediaType=" + mediaType + ", bytes="
                    + content.length + "]";
        }
    }

    public RagMessage {
        if (kind == null || (kind != Kind.ORIGINAL && !"user".equals(role))) {
            throw new IllegalArgumentException("Only user messages may carry application data");
        }
        if (role == null || role.isBlank()) {
            throw new IllegalArgumentException("A message requires a role");
        }
        if (parts == null || parts.isEmpty()) {
            throw new IllegalArgumentException("A message requires at least one part");
        }
        parts = List.copyOf(parts);
    }

    public static RagMessage system(String text) {
        return new RagMessage("system", List.of(new TextPart(text)));
    }

    public static RagMessage assistant(String text) {
        return new RagMessage("assistant", List.of(new TextPart(text)));
    }

    public static RagMessage user(String text, List<ImagePart> images) {
        return user(text, images, Kind.ORIGINAL);
    }

    public static RagMessage context(String text, List<ImagePart> images) {
        return user(text, images, Kind.APPLICATION_CONTEXT);
    }

    private static RagMessage user(String text, List<ImagePart> images, Kind kind) {
        List<Part> parts = new ArrayList<>();
        parts.add(new TextPart(text));
        if (images != null) {
            parts.addAll(images);
        }
        return new RagMessage("user", parts, kind);
    }

    public List<ImagePart> images() {
        return parts.stream().filter(part -> part instanceof ImagePart)
                .map(part -> (ImagePart) part).toList();
    }

    public String text() {
        StringBuilder value = new StringBuilder();
        for (Part part : parts) {
            if (part instanceof TextPart textPart) {
                if (!value.isEmpty()) {
                    value.append('\n');
                }
                value.append(textPart.text());
            }
        }
        return value.toString();
    }
}
