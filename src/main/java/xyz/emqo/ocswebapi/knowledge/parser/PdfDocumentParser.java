package xyz.emqo.ocswebapi.knowledge.parser;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * PDF 解析器(.pdf): 使用 PDFBox 3.x 提取正文文本
 */
@Component
public class PdfDocumentParser implements DocumentParser {

    private static final Pattern PARAGRAPH_SPLIT = Pattern.compile("\\R[ \\t]*\\R+");

    @Override
    public Set<String> supportedExtensions() {
        return Set.of("pdf");
    }

    @Override
    public List<String> parse(Path file) throws IOException {
        try (PDDocument document = Loader.loadPDF(file.toFile())) {
            if (document.isEncrypted()) {
                throw new IOException("PDF 文件已加密, 无法提取正文");
            }
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            String text = stripper.getText(document);
            if (text == null || text.isBlank()) {
                return List.of();
            }
            List<String> paragraphs = new ArrayList<>();
            for (String part : PARAGRAPH_SPLIT.split(text)) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty()) {
                    paragraphs.add(trimmed);
                }
            }
            return paragraphs;
        }
    }

}
