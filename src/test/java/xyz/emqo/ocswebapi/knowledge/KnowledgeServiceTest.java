package xyz.emqo.ocswebapi.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import xyz.emqo.ocswebapi.knowledge.model.KnowledgeStatus;
import xyz.emqo.ocswebapi.knowledge.model.SearchHit;
import xyz.emqo.ocswebapi.knowledge.parser.CsvDocumentParser;
import xyz.emqo.ocswebapi.knowledge.parser.DocumentParser;
import xyz.emqo.ocswebapi.knowledge.parser.JsonDocumentParser;
import xyz.emqo.ocswebapi.knowledge.parser.OfficeDocumentParser;
import xyz.emqo.ocswebapi.knowledge.parser.PdfDocumentParser;
import xyz.emqo.ocswebapi.knowledge.parser.PlainTextParser;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KnowledgeServiceTest {

    @TempDir
    Path tempDir;

    private KnowledgeService createService(Path dir) {
        KnowledgeConfig config = new KnowledgeConfig();
        config.setEnabled(true);
        config.setDir(dir.toString());
        config.setAutoReload(false);
        config.setChunkSize(300);
        config.setChunkOverlap(50);
        config.setTopK(3);
        config.setMinScore(0.15);
        config.setMaxContextChars(400);

        List<DocumentParser> parsers = List.of(
                new PlainTextParser(),
                new JsonDocumentParser(new ObjectMapper()),
                new CsvDocumentParser(),
                new PdfDocumentParser(),
                new OfficeDocumentParser()
        );
        return new KnowledgeService(config, parsers);
    }

    @Test
    void scansSubdirectoriesIgnoresHiddenFilesAndRetrievesRelevantChunks() throws Exception {
        Path subDir = tempDir.resolve("计算机网络");
        Files.createDirectories(subDir);
        Files.writeString(subDir.resolve("tcp.md"),
                "TCP 建立连接需要三次握手，断开连接需要四次挥手。HTTP 默认端口是 80，HTTPS 默认端口是 443。",
                StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("biology.txt"),
                "线粒体是真核细胞进行有氧呼吸的主要场所，被称为细胞的动力车间。",
                StandardCharsets.UTF_8);
        // 隐藏文件与 Office 临时锁文件应被忽略
        Files.writeString(tempDir.resolve(".hidden.txt"), "不应被索引", StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("~$temp.txt"), "临时锁文件", StandardCharsets.UTF_8);
        // 损坏 PDF 应记录在 failedFiles 而不影响其他文件
        Files.writeString(tempDir.resolve("bad.pdf"), "corrupt", StandardCharsets.UTF_8);

        KnowledgeService service = createService(tempDir);
        KnowledgeStatus status = service.reload();

        assertEquals(2, status.getFileCount());
        assertTrue(status.getIndexedFiles().contains("计算机网络/tcp.md"));
        assertTrue(status.getIndexedFiles().contains("biology.txt"));
        assertTrue(status.getFailedFiles().containsKey("bad.pdf"));

        List<SearchHit> hits = service.search("TCP建立连接需要几次握手？", "A. 二次\nB. 三次\nC. 四次");
        assertFalse(hits.isEmpty());
        assertEquals("计算机网络/tcp.md", hits.get(0).source());
        assertTrue(hits.get(0).content().contains("三次握手"));

        // 完全不相关的问题应被 minScore 过滤
        List<SearchHit> irrelevant = service.search("量子力学薛定谔方程的波函数物理意义是什么？", null);
        assertTrue(irrelevant.isEmpty());
    }

    @Test
    void detectsFileChangesAndIncrementsVersionOnHotReload() throws Exception {
        Path note = tempDir.resolve("note.txt");
        Files.writeString(note, "初始内容：光合作用发生在叶绿体。", StandardCharsets.UTF_8);

        KnowledgeService service = createService(tempDir);
        service.reload();
        long v1 = service.getIndexVersion();
        assertFalse(service.reloadIfChanged());

        // 新增文件后指纹应变化并触发重载
        Files.writeString(tempDir.resolve("new.txt"), "新增内容：DNA双螺旋结构由沃森和克里克提出。", StandardCharsets.UTF_8);
        assertTrue(service.reloadIfChanged());
        assertTrue(service.getIndexVersion() > v1);

        List<SearchHit> hits = service.search("DNA双螺旋结构是谁提出的？", null);
        assertFalse(hits.isEmpty());
        assertEquals("new.txt", hits.get(0).source());
    }

    @Test
    void formatContextRespectsMaxContextChars() {
        KnowledgeService service = createService(tempDir);
        String longText = "这是一段很长的参考资料内容。".repeat(40);
        String formatted = service.formatContextForPrompt(List.of(
                new SearchHit("a.txt", 0, 0.9, longText),
                new SearchHit("b.txt", 0, 0.8, longText)
        ));
        assertTrue(formatted.length() <= 403); // 400 + "..."
    }

}
