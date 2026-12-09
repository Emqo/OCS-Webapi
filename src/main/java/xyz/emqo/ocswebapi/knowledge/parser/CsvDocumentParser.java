package xyz.emqo.ocswebapi.knowledge.parser;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * CSV 解析器(.csv): 兼容 UTF-8 BOM / GB18030 与 RFC 4180 引号转义, 按表头拼接为语义行
 */
@Component
public class CsvDocumentParser implements DocumentParser {

    @Override
    public Set<String> supportedExtensions() {
        return Set.of("csv");
    }

    @Override
    public List<String> parse(Path file) throws IOException {
        String raw = TextEncodingHelper.readString(file);
        if (raw.isBlank()) {
            return List.of();
        }
        List<List<String>> rows = parseRows(raw);
        if (rows.isEmpty()) {
            return List.of();
        }

        List<String> headers = rows.get(0);
        boolean hasHeader = rows.size() > 1 && headers.stream().anyMatch(h -> !h.isBlank());
        List<String> segments = new ArrayList<>();

        int startRow = hasHeader ? 1 : 0;
        for (int i = startRow; i < rows.size(); i++) {
            List<String> row = rows.get(i);
            StringBuilder sb = new StringBuilder();
            for (int col = 0; col < row.size(); col++) {
                String value = row.get(col).trim();
                if (value.isEmpty()) {
                    continue;
                }
                if (!sb.isEmpty()) {
                    sb.append(" | ");
                }
                if (hasHeader && col < headers.size() && !headers.get(col).isBlank()) {
                    sb.append(headers.get(col).trim()).append(": ").append(value);
                } else {
                    sb.append(value);
                }
            }
            if (!sb.isEmpty()) {
                segments.add(sb.toString());
            }
        }
        return segments;
    }

    private List<List<String>> parseRows(String raw) {
        List<List<String>> rows = new ArrayList<>();
        List<String> currentRow = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean inQuotes = false;

        int len = raw.length();
        for (int i = 0; i < len; i++) {
            char c = raw.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < len && raw.charAt(i + 1) == '"') {
                        cell.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    cell.append(c);
                }
            } else {
                if (c == '"' && cell.isEmpty()) {
                    inQuotes = true;
                } else if (c == ',') {
                    currentRow.add(cell.toString());
                    cell.setLength(0);
                } else if (c == '\r' || c == '\n') {
                    if (c == '\r' && i + 1 < len && raw.charAt(i + 1) == '\n') {
                        i++;
                    }
                    currentRow.add(cell.toString());
                    cell.setLength(0);
                    if (currentRow.stream().anyMatch(s -> !s.isBlank())) {
                        rows.add(currentRow);
                    }
                    currentRow = new ArrayList<>();
                } else {
                    cell.append(c);
                }
            }
        }
        if (!cell.isEmpty() || !currentRow.isEmpty()) {
            currentRow.add(cell.toString());
            if (currentRow.stream().anyMatch(s -> !s.isBlank())) {
                rows.add(currentRow);
            }
        }
        return rows;
    }

}
