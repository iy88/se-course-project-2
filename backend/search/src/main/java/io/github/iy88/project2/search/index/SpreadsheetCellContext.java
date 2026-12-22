package io.github.iy88.project2.search.index;

import io.github.iy88.project2.contracts.course.MaterialPorts.Block;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/** Supplies short labels from explicit cells in the same frozen workbook and worksheet. */
final class SpreadsheetCellContext {
    private static final Pattern CELL = Pattern.compile("sheet=([1-9][0-9]{0,8})&cell=([A-Z]{1,3})([1-9][0-9]{0,6})");
    private static final int HEADER_MAX_CODE_POINTS = 48;
    private static final int ROW_LABEL_MAX_CODE_POINTS = 32;

    private final Map<Cell, String> labels = new HashMap<>();

    SpreadsheetCellContext(List<Block> blocks) {
        for (Block block : blocks) {
            Cell cell = Cell.from(block);
            if (cell != null && (cell.row() == 1 || cell.column().equals("A"))) {
                int limit = cell.row() == 1 ? HEADER_MAX_CODE_POINTS : ROW_LABEL_MAX_CODE_POINTS;
                labels.merge(cell, shortLabel(block.text(), limit), (first, duplicate) -> "");
            }
        }
    }

    String forBlock(Block block) {
        Cell cell = Cell.from(block);
        if (cell == null || cell.row() == 1) {
            return "";
        }
        StringBuilder context = new StringBuilder();
        append(context, "Column header", new Cell(cell.fileId(), cell.sheet(), cell.column(), 1));
        if (!cell.column().equals("A")) {
            append(context, "Row label", new Cell(cell.fileId(), cell.sheet(), "A", cell.row()));
        }
        return context.isEmpty() ? "" : context.append("Cell value:").toString();
    }

    private void append(StringBuilder context, String description, Cell cell) {
        String value = labels.getOrDefault(cell, "");
        if (!value.isEmpty()) {
            context.append(description).append(" [").append(cell.unitRef()).append("]: ")
                    .append(value).append('\n');
        }
    }

    private static String shortLabel(String source, int limit) {
        if (source == null || source.length() > limit * 2) {
            return "";
        }
        String text = source.strip();
        if (text.codePointCount(0, text.length()) > limit
                || text.codePoints().anyMatch(ch -> Character.isISOControl(ch) || ch == 0x2028 || ch == 0x2029)) {
            return "";
        }
        return text;
    }

    private record Cell(UUID fileId, String sheet, String column, int row) {
        private static Cell from(Block block) {
            if (block.fileId() == null || block.unitRef() == null) {
                return null;
            }
            var match = CELL.matcher(block.unitRef());
            if (!match.matches()) {
                return null;
            }
            String column = match.group(2);
            int row = Integer.parseInt(match.group(3));
            if ((column.length() == 3 && column.compareTo("XFD") > 0) || row > 1_048_576) {
                return null;
            }
            return new Cell(block.fileId(), match.group(1), column, row);
        }

        String unitRef() {
            return "sheet=" + sheet + "&cell=" + column + row;
        }
    }
}
