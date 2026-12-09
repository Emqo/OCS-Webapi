package xyz.emqo.ocswebapi.knowledge.parser;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DocumentParserTest {

    @TempDir
    Path tempDir;

    @Test
    void plainTextParserReadsUtf8AndGbk() throws Exception {
        PlainTextParser parser = new PlainTextParser();

        Path utf8File = tempDir.resolve("notes.md");
        Files.writeString(utf8File, "# 第一章\n\n光合作用在叶绿体中进行。\n\n呼吸作用释放能量。", StandardCharsets.UTF_8);
        List<String> utf8Segments = parser.parse(utf8File);
        assertEquals(3, utf8Segments.size());
        assertTrue(utf8Segments.get(1).contains("光合作用"));

        Path gbkFile = tempDir.resolve("gbk.txt");
        Files.write(gbkFile, "中国特色社会主义的本质特征是中国共产党领导。".getBytes(Charset.forName("GB18030")));
        List<String> gbkSegments = parser.parse(gbkFile);
        assertEquals(1, gbkSegments.size());
        assertTrue(gbkSegments.get(0).contains("中国特色社会主义"));
    }

    @Test
    void jsonParserFlattensArrayOfObjects() throws Exception {
        JsonDocumentParser parser = new JsonDocumentParser(new ObjectMapper());
        Path jsonFile = tempDir.resolve("bank.json");
        Files.writeString(jsonFile, """
                [
                  {"question": "水的化学式是什么？", "answer": "H2O"},
                  {"question": "氧气化学式", "answer": "O2"}
                ]
                """, StandardCharsets.UTF_8);

        List<String> segments = parser.parse(jsonFile);
        assertEquals(2, segments.size());
        assertTrue(segments.get(0).contains("水的化学式"));
        assertTrue(segments.get(0).contains("H2O"));
    }

    @Test
    void csvParserJoinsHeadersAndHandlesQuotes() throws Exception {
        CsvDocumentParser parser = new CsvDocumentParser();
        Path csvFile = tempDir.resolve("qa.csv");
        Files.writeString(csvFile, "\uFEFF题目,答案\n\"太阳系最大的行星,是哪颗?\",木星\n", StandardCharsets.UTF_8);

        List<String> segments = parser.parse(csvFile);
        assertEquals(1, segments.size());
        assertTrue(segments.get(0).contains("题目: 太阳系最大的行星,是哪颗?"));
        assertTrue(segments.get(0).contains("答案: 木星"));
    }

    @Test
    void pdfParserExtractsTextAndRejectsCorruptPdf() throws Exception {
        PdfDocumentParser parser = new PdfDocumentParser();
        Path pdfFile = tempDir.resolve("sample.pdf");
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                cs.newLineAtOffset(50, 700);
                cs.showText("TCP uses three-way handshake to establish a connection.");
                cs.endText();
            }
            doc.save(pdfFile.toFile());
        }

        List<String> segments = parser.parse(pdfFile);
        assertTrue(segments.stream().anyMatch(s -> s.contains("three-way handshake")));

        Path corruptPdf = tempDir.resolve("broken.pdf");
        Files.writeString(corruptPdf, "not a pdf", StandardCharsets.UTF_8);
        assertThrows(Exception.class, () -> parser.parse(corruptPdf));
    }

    @Test
    void officeParserExtractsDocxAndXlsx() throws Exception {
        OfficeDocumentParser parser = new OfficeDocumentParser();

        Path docxFile = tempDir.resolve("lecture.docx");
        try (XWPFDocument doc = new XWPFDocument();
             OutputStream out = Files.newOutputStream(docxFile)) {
            XWPFParagraph p = doc.createParagraph();
            p.createRun().setText("操作系统四大特征是并发、共享、虚拟和异步。");
            XWPFTable table = doc.createTable(1, 2);
            table.getRow(0).getCell(0).setText("进程");
            table.getRow(0).getCell(1).setText("资源分配的基本单位");
            doc.write(out);
        }
        List<String> docxSegments = parser.parse(docxFile);
        assertTrue(docxSegments.stream().anyMatch(s -> s.contains("并发、共享、虚拟和异步")));
        assertTrue(docxSegments.stream().anyMatch(s -> s.contains("资源分配的基本单位")));

        Path xlsxFile = tempDir.resolve("sheet.xlsx");
        try (XSSFWorkbook wb = new XSSFWorkbook();
             OutputStream out = Files.newOutputStream(xlsxFile)) {
            XSSFSheet sheet = wb.createSheet("题库");
            XSSFRow header = sheet.createRow(0);
            header.createCell(0).setCellValue("知识点");
            header.createCell(1).setCellValue("结论");
            XSSFRow row1 = sheet.createRow(1);
            row1.createCell(0).setCellValue("HTTP默认端口");
            row1.createCell(1).setCellValue("80");
            wb.write(out);
        }
        List<String> xlsxSegments = parser.parse(xlsxFile);
        assertEquals(1, xlsxSegments.size());
        assertTrue(xlsxSegments.get(0).contains("知识点: HTTP默认端口"));
        assertTrue(xlsxSegments.get(0).contains("结论: 80"));
    }

    @Test
    void pdfCleanParagraphRemovesCjkLineWrapSpacesButKeepsEnglishSpaces() {
        String raw = "从自身成长和学校发展的\n角度提出合理化建议，培育 专业技能与 TCP protocol 知识。";
        String cleaned = PdfDocumentParser.cleanPdfParagraph(raw);
        assertEquals("从自身成长和学校发展的角度提出合理化建议，培育专业技能与 TCP protocol 知识。", cleaned);
    }

}
