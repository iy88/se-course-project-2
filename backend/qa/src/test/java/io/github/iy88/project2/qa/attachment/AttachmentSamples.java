package io.github.iy88.project2.qa.attachment;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;

final class AttachmentSamples {
    private AttachmentSamples() { }

    record Sample(String name, String type, byte[] content) { }

    static List<Sample> supported() throws IOException {
        String office = "application/vnd.openxmlformats-officedocument.";
        byte[] text = "one,two".getBytes(StandardCharsets.UTF_8);
        return List.of(
                new Sample("a.pdf", "application/pdf", rawPdf(1)),
                new Sample("a.docx", office + "wordprocessingml.document", zip("word/document.xml", "<doc/>")),
                new Sample("a.pptx", office + "presentationml.presentation", zip("ppt/presentation.xml", "<p/>")),
                new Sample("a.xlsx", office + "spreadsheetml.sheet", zip("xl/workbook.xml", "<book/>")),
                new Sample("a.png", "image/png", image("png", 3, 2)),
                new Sample("a.jpeg", "image/jpeg", image("jpeg", 3, 2)),
                new Sample("a.jpg", "image/jpg", image("jpeg", 3, 2)),
                new Sample("a.txt", "text/plain", text),
                new Sample("a.md", "text/markdown", text),
                new Sample("a.csv", "text/csv", text));
    }

    static byte[] rawPdf(int pages) {
        StringBuilder text = new StringBuilder("%PDF-1.4\n");
        for (int page = 1; page <= pages; page++) {
            text.append(page).append(" 0 obj<</Type /Page /Parent 1 0 R>>endobj\n");
        }
        text.append("%%EOF\n");
        return text.toString().getBytes(StandardCharsets.US_ASCII);
    }

    static byte[] image(String format, int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(image, format, output);
        return output.toByteArray();
    }

    static byte[] zip(String name, String content) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output, StandardCharsets.UTF_8)) {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(content.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return output.toByteArray();
    }
}
