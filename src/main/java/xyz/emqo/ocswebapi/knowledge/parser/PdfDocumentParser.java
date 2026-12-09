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
 * PDF 解析器(.pdf): 使用 PDFBox 3.x 提取正文文本, 并清理 PDF 折行导致的中文间多余空格
 */
@Component
public class PdfDocumentParser implements DocumentParser {

    private static final Pattern PARAGRAPH_SPLIT = Pattern.compile("\\R[ \\t]*\\R+");
    private static final Pattern CJK_LINE_WRAP = Pattern.compile(
            "(?<=[\\p{IsHan}，。、；：！？（）【】《》“”‘’])[ \\t]*\\R[ \\t]*(?=[\\p{IsHan}，。、；：！？（）【】《》“”‘’])");
    private static final Pattern CJK_INNER_SPACE = Pattern.compile(
            "(?<=[\\p{IsHan}])[ \\t]+(?=[\\p{IsHan}])");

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
                String cleaned = cleanPdfParagraph(part);
                if (!cleaned.isEmpty()) {
                    paragraphs.add(cleaned);
                }
            }
            return paragraphs;
        }
    }

    static String cleanPdfParagraph(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String s = CJK_LINE_WRAP.matcher(raw).replaceAll("");
        s = CJK_INNER_SPACE.matcher(s).replaceAll("");
        return s.trim();
    }

}
