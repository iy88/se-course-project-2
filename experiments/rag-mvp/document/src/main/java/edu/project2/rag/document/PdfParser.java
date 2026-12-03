package edu.project2.rag.document;

import edu.project2.rag.document.ParsedDocument.Chunk;
import edu.project2.rag.document.ParsedDocument.Image;
import edu.project2.rag.document.ParsedDocument.Locator;
import edu.project2.rag.document.ParsedDocument.Region;
import edu.project2.rag.document.ParsedDocument.Relationship;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

final class PdfParser {
    private PdfParser() {}

    static void parse(byte[] source, DocumentParts parts) throws IOException {
        try (var document = Loader.loadPDF(source)) {
            if (!document.getCurrentAccessPermission().canExtractContent()) {
                throw new IOException("PDF 禁止提取内容。");
            }
            var pages = new PageText();
            int limit = Math.min(document.getNumberOfPages(), DocumentParser.MAX_UNITS);
            if (limit < document.getNumberOfPages()) {
                parts.warn("PDF 超过 200 页，仅解析前 200 页。");
            }
            pages.setEndPage(limit);
            pages.writeText(document, Writer.nullWriter());
            for (int index = 0; index < limit; index++) {
                int number = index + 1;
                var page = document.getPage(index);
                var blocks = pages.byPage.getOrDefault(number, List.of());
                var text = new ArrayList<PageChunks>();
                for (int i = 0; i < blocks.size(); i++) {
                    TextBlock block = blocks.get(i);
                    String path = "page/" + number + "/block/" + (i + 1);
                    var locator = Locator.page(number, path, region(page, block.bounds()));
                    text.add(new PageChunks(block.caption(), parts.text(block.text(), locator), locator.region()));
                }

                var graphics = new PageImages(page, number, parts);
                graphics.processPage(page);
                for (Image image : graphics.images) {
                    attach(parts, page.getRotation(), image, text);
                }

                if (text.isEmpty() && !graphics.images.isEmpty()) {
                    parts.warn("部分 PDF 页无法提取文字，图像保留页码与区域。");
                }
                if (text.isEmpty() && graphics.images.isEmpty() && graphics.vectorPainted
                        && parts.canReadAnotherImage()) {
                    double longestEdge = Math.max(page.getCropBox().getWidth(), page.getCropBox().getHeight());
                    if (longestEdge > 0) {
                        float scale = (float) Math.min(1.5, 1400 / longestEdge);
                        var locator = Locator.page(number, "page/" + number + "/preview", new Region(0, 0, 1, 1));
                        Image preview = parts.raster(new PDFRenderer(document).renderImage(index, scale), locator);
                        if (preview != null) {
                            parts.imageOnly(preview, parts.fileName + " 第 " + number + " 页预览");
                            parts.warn("部分无可提取文字的矢量页已保留页图。");
                        }
                    }
                }
            }
        }
    }

    private static void attach(DocumentParts parts, int rotation, Image image, List<PageChunks> blocks) {
        boolean quarterTurn = rotation == 90 || rotation == 270;
        var usable = blocks.stream().filter(block -> block.region() != null && !block.chunks().isEmpty()).toList();
        var byDistance = Comparator.comparingDouble((PageChunks block) ->
                distance(image.locator().region(), block.region(), quarterTurn));
        var caption = usable.stream().filter(PageChunks::caption)
                .filter(block -> distance(image.locator().region(), block.region(), quarterTurn) <= 0.13)
                .min(byDistance);
        if (caption.isPresent()) {
            parts.link(caption.get().chunks().getFirst(), image, Relationship.CAPTION);
        }
        var nearby = usable.stream().filter(block -> !block.caption())
                .filter(block -> distance(image.locator().region(), block.region(), quarterTurn) <= 0.15)
                .min(byDistance);
        if (nearby.isPresent()) {
            parts.link(nearby.get().chunks().getFirst(), image, Relationship.NEARBY_TEXT);
        }
        if (caption.isEmpty() && nearby.isEmpty()) {
            parts.imageOnly(image, parts.fileName + " 第 " + image.locator().page() + " 页图片");
        }
    }

    private static double distance(Region first, Region second, boolean quarterTurn) {
        double horizontal = gap(first.x(), first.width(), second.x(), second.width());
        double vertical = gap(first.y(), first.height(), second.y(), second.height());
        return quarterTurn ? horizontal + 2 * vertical : vertical + 2 * horizontal;
    }

    private static double gap(double start, double size, double otherStart, double otherSize) {
        return Math.max(0, Math.max(start - otherStart - otherSize, otherStart - start - size));
    }

    /** Converts crop-relative PDF coordinates into normalized display coordinates. */
    private static Region region(PDPage page, Rectangle2D box) {
        var crop = page.getCropBox();
        double width = crop.getWidth();
        double height = crop.getHeight();
        if (width <= 0 || height <= 0 || box == null) {
            return null;
        }
        double left = Math.clamp(box.getMinX() / width, 0, 1);
        double right = Math.clamp(box.getMaxX() / width, 0, 1);
        double bottom = Math.clamp(box.getMinY() / height, 0, 1);
        double top = Math.clamp(box.getMaxY() / height, 0, 1);
        double dx = right - left;
        double dy = top - bottom;
        if (!Double.isFinite(dx + dy) || dx <= 0 || dy <= 0) {
            return null;
        }
        return switch (page.getRotation()) {
            case 90 -> new Region(bottom, left, dy, dx);
            case 180 -> new Region(1 - right, bottom, dx, dy);
            case 270 -> new Region(1 - top, 1 - right, dy, dx);
            default -> new Region(left, 1 - top, dx, dy);
        };
    }

    private record PageChunks(boolean caption, List<Chunk> chunks, Region region) {}

    private record TextBlock(String text, Rectangle2D bounds, boolean caption) {}

    private static final class PageText extends PDFTextStripper {
        private final Map<Integer, List<TextBlock>> byPage = new HashMap<>();
        private final StringBuilder line = new StringBuilder();
        private final StringBuilder paragraph = new StringBuilder();
        private Rectangle2D lineBounds;
        private Rectangle2D paragraphBounds;

        PageText() {
            setSortByPosition(true);
        }

        @Override protected void writeString(String value, List<TextPosition> positions) {
            line.append(value);
            for (TextPosition position : positions) {
                var matrix = position.getTextMatrix();
                double x = matrix.getTranslateX();
                double y = matrix.getTranslateY();
                double dx = position.getEndX() - x;
                double dy = position.getEndY() - y;
                double length = Math.max(0.01, Math.hypot(dx, dy));
                double rise = Math.max(1, position.getHeight());
                var glyph = new Rectangle2D.Double(x, y, 0, 0);
                glyph.add(x + dx, y + dy);
                glyph.add(x - dy * rise / length, y + dx * rise / length);
                glyph.add(x + dx - dy * rise / length, y + dy + dx * rise / length);
                lineBounds = union(lineBounds, glyph);
            }
        }

        @Override protected void writeWordSeparator() { line.append(' '); }

        @Override protected void writeLineSeparator() { flushLine(); }

        @Override protected void writeParagraphStart() { flushParagraph(); }

        @Override protected void writeParagraphEnd() { flushParagraph(); }

        @Override protected void endPage(PDPage page) { flushParagraph(); }

        private void flushLine() {
            String value = line.toString().strip();
            if (!value.isEmpty()) {
                if (DocumentParts.isCaption(value)) {
                    emitParagraph();
                    emit(value, lineBounds, true);
                }
                else {
                    if (!paragraph.isEmpty()) {
                        paragraph.append('\n');
                    }
                    paragraph.append(value);
                    paragraphBounds = union(paragraphBounds, lineBounds);
                }
            }
            line.setLength(0);
            lineBounds = null;
        }

        private void flushParagraph() {
            flushLine();
            emitParagraph();
        }

        private void emitParagraph() {
            if (!paragraph.isEmpty()) {
                emit(paragraph.toString(), paragraphBounds, false);
                paragraph.setLength(0);
                paragraphBounds = null;
            }
        }

        private void emit(String text, Rectangle2D bounds, boolean caption) {
            byPage.computeIfAbsent(getCurrentPageNo(), ignored -> new ArrayList<>())
                    .add(new TextBlock(text, bounds, caption));
        }

        private static Rectangle2D union(Rectangle2D existing, Rectangle2D next) {
            if (existing == null || next == null) {
                return existing == null ? next : existing;
            }
            return existing.createUnion(next);
        }
    }

    private static final class PageImages extends PDFGraphicsStreamEngine {
        private final PDPage page;
        private final int pageNumber;
        private final DocumentParts parts;
        private final List<Image> images = new ArrayList<>();
        private final Path2D.Float path = new Path2D.Float();
        private int occurrence;
        private int pendingClip = -1;
        private boolean vectorPainted;

        PageImages(PDPage page, int pageNumber, DocumentParts parts) {
            super(page);
            this.page = page;
            this.pageNumber = pageNumber;
            this.parts = parts;
        }

        @Override public void drawImage(PDImage image) {
            if (!parts.canReadAnotherImage()) {
                parts.warn("部分图片超过解析数量上限，已省略。");
                return;
            }
            if (!parts.checkImageDimensions(image.getWidth(), image.getHeight())) {
                return;
            }
            var crop = page.getCropBox();
            var matrix = getGraphicsState().getCurrentTransformationMatrix();
            Point2D start = matrix.transformPoint(0, 0);
            var outline = new Path2D.Float();
            outline.moveTo(start.getX(), start.getY());
            for (Point2D point : List.of(matrix.transformPoint(1, 0), matrix.transformPoint(1, 1),
                    matrix.transformPoint(0, 1))) {
                outline.lineTo(point.getX(), point.getY());
            }
            outline.closePath();
            var visible = new Area(outline);
            visible.intersect(getGraphicsState().getCurrentClippingPath());
            var box = visible.getBounds2D();
            box.setRect(box.getX() - crop.getLowerLeftX(), box.getY() - crop.getLowerLeftY(),
                    box.getWidth(), box.getHeight());
            Region bounds = region(page, box);
            if (bounds == null) {
                return;
            }
            var locator = Locator.page(pageNumber, "page/" + pageNumber + "/image/" + ++occurrence, bounds);
            try {
                Image raster = parts.raster(image.getImage(), locator);
                if (raster != null) {
                    images.add(raster);
                }
            }
            catch (IOException ex) {
                parts.warn("部分 PDF 嵌入图片无法解码，已跳过。");
            }
        }

        @Override public void appendRectangle(Point2D a, Point2D b, Point2D c, Point2D d) {
            path.moveTo(a.getX(), a.getY());
            path.lineTo(b.getX(), b.getY());
            path.lineTo(c.getX(), c.getY());
            path.lineTo(d.getX(), d.getY());
            path.closePath();
        }
        @Override public void moveTo(float x, float y) { path.moveTo(x, y); }
        @Override public void lineTo(float x, float y) { path.lineTo(x, y); }
        @Override public void curveTo(float x, float y, float u, float v, float a, float b) {
            path.curveTo(x, y, u, v, a, b);
        }
        @Override public Point2D getCurrentPoint() { return path.getCurrentPoint(); }
        @Override public void closePath() { path.closePath(); }
        @Override public void endPath() {
            if (pendingClip != -1) {
                path.setWindingRule(pendingClip);
                getGraphicsState().intersectClippingPath(new Area(path));
                pendingClip = -1;
            }
            path.reset();
        }
        @Override public void clip(int rule) { pendingClip = rule; }
        @Override public void strokePath() { vectorPainted = true; endPath(); }
        @Override public void fillPath(int rule) { vectorPainted = true; endPath(); }
        @Override public void fillAndStrokePath(int rule) { vectorPainted = true; endPath(); }
        @Override public void shadingFill(COSName name) { vectorPainted = true; }
    }
}
