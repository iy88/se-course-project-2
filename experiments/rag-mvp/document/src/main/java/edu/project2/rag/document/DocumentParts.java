package edu.project2.rag.document;

import edu.project2.rag.document.ParsedDocument.Chunk;
import edu.project2.rag.document.ParsedDocument.ChunkImage;
import edu.project2.rag.document.ParsedDocument.Image;
import edu.project2.rag.document.ParsedDocument.Locator;
import edu.project2.rag.document.ParsedDocument.Relationship;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

final class DocumentParts {
    static final int CHUNK_CODE_POINTS = 1200;
    static final long MAX_IMAGE_PIXELS = 16_000_000;
    private static final int MAX_TEXT_UTF16 = 1_500_000;
    private static final int MAX_ASSET_BYTES = 8 * 1024 * 1024;
    private static final int MAX_TOTAL_IMAGE_BYTES = 24 * 1024 * 1024;
    private static final int MAX_IMAGES = 128;
    private static final Pattern CAPTION = Pattern.compile(
            "^(?:图\\s*[〇一二三四五六七八九十\\d]+|fig(?:ure)?[. ]*\\d+)(?:[/\\s.：:—-]|$).*",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    final String fileName;
    private final String sourceDigest;
    private final List<Chunk> chunks = new ArrayList<>();
    private final List<Image> images = new ArrayList<>();
    private final List<ChunkImage> links = new ArrayList<>();
    private final Set<String> warnings = new LinkedHashSet<>();
    private final Set<String> linkedPairs = new HashSet<>();
    private final Map<String, Integer> nextLinkOrdinal = new HashMap<>();
    private final Map<String, byte[]> assets = new LinkedHashMap<>();
    private int assetBytes;
    private int textLength;

    DocumentParts(String fileName, byte[] source) {
        this.fileName = fileName;
        sourceDigest = sha256(source);
    }

    List<Chunk> text(String text, Locator locator) {
        return split(text, locator, false);
    }

    private List<Chunk> split(String raw, Locator locator, boolean visualOnly) {
        String text = raw.strip();
        if (text.isEmpty()) {
            return List.of();
        }
        List<Chunk> added = new ArrayList<>();
        int offset = 0;
        while (offset < text.length()) {
            int end = offset;
            for (int count = 0; end < text.length() && count < CHUNK_CODE_POINTS; count++) {
                end += Character.charCount(text.codePointAt(end));
            }
            if (end < text.length()) {
                for (int split = end - 1; split >= Math.max(offset, end - 240); split--) {
                    char c = text.charAt(split);
                    if (c == '\n' || c == ' ' || c == '。' || c == '；') {
                        end = split + 1;
                        break;
                    }
                }
            }
            String segment = text.substring(offset, end).strip();
            if (!segment.isEmpty()) {
                if (textLength + segment.length() > MAX_TEXT_UTF16) {
                    warn("已达到单份文档的提取文本上限，末尾部分已省略。");
                    break;
                }
                int ordinal = chunks.size() + 1;
                var chunk = new Chunk("c" + ordinal, ordinal, segment, locator, added.size() + 1, visualOnly);
                chunks.add(chunk);
                added.add(chunk);
                textLength += segment.length();
            }
            offset = end;
        }
        return added;
    }

    Image raster(byte[] encoded, Locator locator) throws IOException {
        if (encoded.length > MAX_ASSET_BYTES || !canReadAnotherImage()) {
            warn("部分图片超过解析数量或容量上限，已省略。");
            return null;
        }
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(encoded))) {
            var available = ImageIO.getImageReaders(input);
            if (!available.hasNext()) {
                warn("部分内嵌图像使用了当前解析器不可读取的格式。");
                return null;
            }
            var reader = available.next();
            try {
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (!checkImageDimensions(width, height)) {
                    return null;
                }
                BufferedImage decoded = reader.read(0);
                return switch (reader.getFormatName().toLowerCase(java.util.Locale.ROOT)) {
                    case "png" -> addImage(encoded, "image/png", width, height, locator);
                    case "jpeg", "jpg" -> addImage(encoded, "image/jpeg", width, height, locator);
                    default -> raster(decoded, locator);
                };
            }
            finally {
                reader.dispose();
            }
        }
    }

    Image raster(BufferedImage image, Locator locator) throws IOException {
        if (image == null || !checkImageDimensions(image.getWidth(), image.getHeight())) {
            return null;
        }
        var output = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", output)) {
            throw new IOException("无法生成 PNG 派生图。");
        }
        return addImage(output.toByteArray(), "image/png", image.getWidth(), image.getHeight(), locator);
    }

    boolean checkImageDimensions(int width, int height) {
        if (width <= 0 || height <= 0 || (long) width * height > MAX_IMAGE_PIXELS) {
            warn("部分图片超过解析像素上限，已省略。");
            return false;
        }
        return true;
    }

    boolean canReadAnotherImage() {
        return images.size() < MAX_IMAGES;
    }

    private Image addImage(byte[] content, String mediaType, int width, int height, Locator locator) {
        String digest = sha256(content);
        boolean existing = assets.containsKey(digest);
        if (!canReadAnotherImage() || content.length > MAX_ASSET_BYTES
                || !existing && assetBytes + content.length > MAX_TOTAL_IMAGE_BYTES) {
            warn("部分图片超过解析数量或容量上限，已省略。");
            return null;
        }
        if (!existing) {
            assets.put(digest, content);
            assetBytes += content.length;
        }
        var occurrence = new Image("i" + (images.size() + 1), digest, mediaType, width, height, locator);
        images.add(occurrence);
        return occurrence;
    }

    void link(Chunk chunk, Image image, Relationship relation) {
        if (linkedPairs.add(chunk.id() + "/" + image.id())) {
            int ordinal = nextLinkOrdinal.merge(chunk.id(), 1, Integer::sum);
            links.add(new ChunkImage(chunk.id(), image.id(), ordinal, relation));
        }
    }

    void imageOnly(Image image, String label) {
        for (var chunk : split(label, image.locator(), true)) {
            link(chunk, image, Relationship.VISUAL_ONLY);
        }
    }

    void warn(String message) {
        warnings.add(message);
    }

    static boolean isCaption(String text) {
        return CAPTION.matcher(text.strip()).matches();
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        }
        catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    ParsedDocument build() {
        if (chunks.isEmpty()) {
            warn("未提取到正文或可用图片，保留文件名。");
            text(fileName, Locator.structure("file"));
        }
        return new ParsedDocument(fileName, sourceDigest, "document-parser-v1", List.copyOf(chunks),
                List.copyOf(images), List.copyOf(links), List.copyOf(warnings), Map.copyOf(assets));
    }
}
