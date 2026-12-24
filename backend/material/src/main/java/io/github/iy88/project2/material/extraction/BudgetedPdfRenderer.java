package io.github.iy88.project2.material.extraction;

import java.io.IOException;
import java.util.List;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.pdmodel.graphics.image.PDInlineImage;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.rendering.PageDrawer;
import org.apache.pdfbox.rendering.PageDrawerParameters;

/** Charge the source raster, including inside forms, independently of the output page size. */
final class BudgetedPdfRenderer extends PDFRenderer {
    private final PdfPageReader reader;

    BudgetedPdfRenderer(PDDocument document, PdfPageReader reader) {
        super(document);
        this.reader = reader;
    }

    void reserveImage(PDImage image) {
        reader.reservePixels(image.getWidth(), image.getHeight());
        // Image masks are decoded by getImage itself, without another drawImage callback.
        COSDictionary dictionary = image.getCOSObject();
        for (int depth = 0; ; depth++) {
            reader.check();
            COSBase mask = dictionary.getDictionaryObject(COSName.SMASK);
            if (!(mask instanceof COSStream)) {
                mask = dictionary.getDictionaryObject(COSName.MASK);
            }
            if (!(mask instanceof COSStream stream)) {
                return;
            }
            if (depth >= 8) {
                throw new PermanentExtractionException("PDF image mask nesting budget exceeded.");
            }
            reader.reservePixels(stream.getInt(COSName.WIDTH), stream.getInt(COSName.HEIGHT));
            dictionary = stream;
        }
    }

    @Override
    protected PageDrawer createPageDrawer(PageDrawerParameters parameters) throws IOException {
        return new PageDrawer(parameters) {
            @Override
            protected void processOperator(Operator operator, List<COSBase> operands) throws IOException {
                reader.chargeOperator();
                // PDFBox expands inline filters in the constructor, before drawImage.
                if ("BI".equals(operator.getName()) && operator.getImageParameters() != null) {
                    COSDictionary data = operator.getImageParameters();
                    reader.reservePixels(data.getInt(COSName.W, COSName.WIDTH),
                            data.getInt(COSName.H, COSName.HEIGHT));
                }
                super.processOperator(operator, operands);
            }

            @Override
            public void drawImage(PDImage image) throws IOException {
                reader.check();
                if (!(image instanceof PDInlineImage)) {
                    reserveImage(image);
                }
                super.drawImage(image);
                reader.check();
            }
        };
    }
}
