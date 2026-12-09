package xyz.emqo.ocswebapi.knowledge.parser;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Office 文档解析器(.docx / .xlsx)
 */
@Component
public class OfficeDocumentParser implements DocumentParser {

    @Override
    public Set<String> supportedExtensions() {
        return Set.of("docx", "xlsx");
    }

    @Override
    public List<String> parse(Path file) throws IOException {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".docx")) {
            return parseDocx(file);
        }
        if (name.endsWith(".xlsx")) {
            return parseXlsx(file);
        }
        return List.of();
    }

    private List<String> parseDocx(Path file) throws IOException {
        List<String> segments = new ArrayList<>();
        try (InputStream in = Files.newInputStream(file);
             XWPFDocument doc = new XWPFDocument(in)) {
            for (XWPFParagraph paragraph : doc.getParagraphs()) {
                String text = paragraph.getText();
                if (text != null && !text.isBlank()) {
                    segments.add(text.trim());
                }
            }
            for (XWPFTable table : doc.getTables()) {
                for (XWPFTableRow row : table.getRows()) {
                    StringBuilder sb = new StringBuilder();
                    for (XWPFTableCell cell : row.getTableCells()) {
                        String cellText = cell.getText();
                        if (cellText != null && !cellText.isBlank()) {
                            if (!sb.isEmpty()) {
                                sb.append(" | ");
                            }
                            sb.append(cellText.trim());
                        }
                    }
                    if (!sb.isEmpty()) {
                        segments.add(sb.toString());
                    }
                }
            }
        }
        return segments;
    }

    private List<String> parseXlsx(Path file) throws IOException {
        List<String> segments = new ArrayList<>();
        DataFormatter formatter = new DataFormatter();
        try (InputStream in = Files.newInputStream(file);
             XSSFWorkbook workbook = new XSSFWorkbook(in)) {
            for (int s = 0; s < workbook.getNumberOfSheets(); s++) {
                Sheet sheet = workbook.getSheetAt(s);
                List<String> headers = null;
                for (Row row : sheet) {
                    List<String> cells = readRowCells(row, formatter);
                    if (cells.stream().allMatch(String::isBlank)) {
                        continue;
                    }
                    if (headers == null) {
                        headers = cells;
                        continue;
                    }
                    StringBuilder sb = new StringBuilder();
                    for (int c = 0; c < cells.size(); c++) {
                        String val = cells.get(c);
                        if (val.isBlank()) {
                            continue;
                        }
                        if (!sb.isEmpty()) {
                            sb.append(" | ");
                        }
                        if (c < headers.size() && !headers.get(c).isBlank()) {
                            sb.append(headers.get(c)).append(": ").append(val);
                        } else {
                            sb.append(val);
                        }
                    }
                    if (!sb.isEmpty()) {
                        segments.add(sb.toString());
                    }
                }
                // 仅有一行数据的 sheet 也保留
                if (headers != null && segments.isEmpty()) {
                    String joined = String.join(" | ", headers.stream().filter(v -> !v.isBlank()).toList());
                    if (!joined.isBlank()) {
                        segments.add(joined);
                    }
                }
            }
        }
        return segments;
    }

    private List<String> readRowCells(Row row, DataFormatter formatter) {
        int lastCell = row.getLastCellNum();
        List<String> cells = new ArrayList<>();
        if (lastCell <= 0) {
            return cells;
        }
        for (int c = 0; c < lastCell; c++) {
            Cell cell = row.getCell(c);
            String text = cell == null ? "" : formatter.formatCellValue(cell).trim();
            cells.add(text);
        }
        return cells;
    }

}
