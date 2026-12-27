package io.github.iy88.project2.maintenance.database;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Small, deterministic Word handouts. Fixed entry times keep object checksums stable across installs. */
final class DemoHandout {
    private static final String TYPES = """
            <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
              <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
              <Default Extension="xml" ContentType="application/xml"/>
              <Override PartName="/word/document.xml"
                ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
            </Types>
            """;
    private static final String RELATIONSHIPS = """
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Target="word/document.xml"
                Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument"/>
            </Relationships>
            """;

    private DemoHandout() { }

    static byte[] encode(String courseName, DemoCourseCatalog.Handout handout) throws IOException {
        var body = new StringBuilder("""
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>
                """);
        paragraph(body, courseName, "145B69", 20, true);
        paragraph(body, handout.title(), "112D48", 36, true);
        for (var part : handout.parts()) {
            paragraph(body, part.title(), "145B69", 25, true);
            for (String text : part.text().split("\\R+")) {
                paragraph(body, text, "20364C", 22, false);
            }
        }
        body.append("""
                <w:sectPr><w:pgSz w:w="11906" w:h="16838"/>
                <w:pgMar w:top="1150" w:bottom="1150" w:left="1250" w:right="1250"
                  w:header="550" w:footer="550" w:gutter="0"/></w:sectPr></w:body></w:document>
                """);
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            write(zip, "[Content_Types].xml", TYPES);
            write(zip, "_rels/.rels", RELATIONSHIPS);
            write(zip, "word/document.xml", body.toString());
        }
        return bytes.toByteArray();
    }

    private static void paragraph(StringBuilder body, String text, String color, int size, boolean heading) {
        String escaped = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        body.append("""
                <w:p><w:pPr>%s<w:spacing w:before="%d" w:after="100" w:line="345" w:lineRule="auto"/></w:pPr>
                <w:r><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri" w:eastAsia="微软雅黑"/>
                %s<w:color w:val="%s"/><w:sz w:val="%d"/></w:rPr><w:t>%s</w:t></w:r></w:p>
                """.formatted(heading ? "<w:keepNext/>" : "", heading ? 200 : 0,
                heading ? "<w:b/>" : "", color, size, escaped));
    }

    private static void write(ZipOutputStream zip, String name, String value) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setTimeLocal(LocalDateTime.of(2020, 1, 1, 0, 0));
        zip.putNextEntry(entry);
        zip.write(value.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}
