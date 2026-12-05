package edu.project2.rag.document;

import edu.project2.rag.document.ParsedDocument.Locator;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.apache.poi.poifs.filesystem.FileMagic;

public final class DocumentParser {
    public static final int MAX_FILE_BYTES = 20 * 1024 * 1024;
    static final int MAX_UNITS = 200;

    public ParsedDocument parse(String submittedName, byte[] source) throws IOException {
        if (source == null || source.length == 0 || source.length > MAX_FILE_BYTES) {
            throw new IllegalArgumentException("请选择非空且不超过 20 MiB 的文件。");
        }
        String fileName = submittedName == null ? "" : submittedName.replace('\\', '/');
        fileName = fileName.substring(fileName.lastIndexOf('/') + 1).strip();
        if (fileName.length() > 255 || fileName.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("文件名过长或含控制字符。");
        }
        int dot = fileName.lastIndexOf('.');
        if (dot <= 0) {
            throw new IllegalArgumentException("文件名需包含可识别的扩展名。");
        }
        String extension = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
        var builder = new DocumentParts(fileName, source);
        var input = new ByteArrayInputStream(source);
        switch (extension) {
            case "pdf" -> {
                requireMagic(source, FileMagic.PDF);
                PdfParser.parse(source, builder);
            }
            case "docx" -> {
                requireMagic(source, FileMagic.OOXML);
                OfficeParser.docx(input, builder);
            }
            case "doc" -> {
                requireMagic(source, FileMagic.OLE2);
                OfficeParser.doc(input, builder);
            }
            case "ppt", "pptx" -> {
                requireMagic(source, "ppt".equals(extension) ? FileMagic.OLE2 : FileMagic.OOXML);
                OfficeParser.slides(input, builder);
            }
            case "xls", "xlsx" -> {
                requireMagic(source, "xls".equals(extension) ? FileMagic.OLE2 : FileMagic.OOXML);
                OfficeParser.workbook(input, builder);
            }
            case "png", "jpg", "jpeg" -> {
                requireMagic(source, "png".equals(extension) ? FileMagic.PNG : FileMagic.JPEG);
                var image = builder.raster(source, Locator.structure("file"));
                if (image != null) {
                    builder.imageOnly(image, fileName);
                }
            }
            case "md", "txt" -> parseUtf8(source, builder);
            default -> throw new IllegalArgumentException("支持 PDF、Word、PowerPoint、Excel、PNG、JPEG、MD 和 TXT。");
        }
        return builder.build();
    }

    private static void requireMagic(byte[] source, FileMagic expected) throws IOException {
        if (FileMagic.valueOf(source) != expected) {
            throw new IOException("文件实际格式与扩展名不符。");
        }
    }

    private static void parseUtf8(byte[] source, DocumentParts parts) throws IOException {
        String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(source)).toString();
        if (text.startsWith("\ufeff")) {
            text = text.substring(1);
        }
        parts.text(text, Locator.structure("text"));
    }
}
