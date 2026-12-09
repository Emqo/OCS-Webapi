package xyz.emqo.ocswebapi.knowledge;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import xyz.emqo.ocswebapi.knowledge.model.KnowledgeChunk;
import xyz.emqo.ocswebapi.knowledge.model.KnowledgeStatus;
import xyz.emqo.ocswebapi.knowledge.model.SearchHit;
import xyz.emqo.ocswebapi.knowledge.parser.DocumentParser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

/**
 * 本地文件夹知识库服务:
 * <ul>
 *     <li>递归扫描 knowledge.dir 下的文档并构建不可变 BM25 内存索引</li>
 *     <li>按目录文件指纹自动热重载(零锁切换, 读请求不阻塞)</li>
 *     <li>为 AnswerService 提供 RAG 上下文检索与格式化</li>
 * </ul>
 */
@Slf4j
@Service
public class KnowledgeService {

    private static final DateTimeFormatter TIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private final KnowledgeConfig config;
    private final Map<String, DocumentParser> parserByExtension;
    private final AtomicReference<Snapshot> snapshotRef = new AtomicReference<>(Snapshot.empty());
    private final AtomicLong versionCounter = new AtomicLong(0);
    private volatile String lastFingerprint = "";
    private ScheduledExecutorService reloadExecutor;

    public KnowledgeService(KnowledgeConfig config, List<DocumentParser> parsers) {
        this.config = config;
        Map<String, DocumentParser> map = new HashMap<>();
        if (parsers != null) {
            for (DocumentParser parser : parsers) {
                for (String ext : parser.supportedExtensions()) {
                    map.put(ext.toLowerCase(Locale.ROOT), parser);
                }
            }
        }
        this.parserByExtension = Collections.unmodifiableMap(map);
    }

    @PostConstruct
    public void init() {
        if (!config.isEnabled()) {
            log.info("本地知识库已关闭(knowledge.enabled=false)");
            return;
        }
        ensureDirectoryExists();
        reload();
        if (config.isAutoReload()) {
            int interval = config.effectiveReloadIntervalSeconds();
            this.reloadExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "knowledge-reload");
                t.setDaemon(true);
                return t;
            });
            this.reloadExecutor.scheduleWithFixedDelay(this::reloadIfChanged, interval, interval, TimeUnit.SECONDS);
            log.info("知识库自动热重载已开启, 检查周期: {}s", interval);
        }
    }

    @PreDestroy
    public void shutdown() {
        if (reloadExecutor != null) {
            reloadExecutor.shutdownNow();
        }
    }

    public boolean isEnabled() {
        return config.isEnabled();
    }

    public long getIndexVersion() {
        return versionCounter.get();
    }

    /**
     * 检索与题目(及选项)最相关的知识库片段
     */
    public List<SearchHit> search(String title, String options) {
        if (!config.isEnabled() || title == null || title.isBlank()) {
            return List.of();
        }
        return snapshotRef.get().index().search(
                title,
                options,
                config.effectiveTopK(),
                config.effectiveMinScore()
        );
    }

    /**
     * 调试/手动检索(支持自定义 topK)
     */
    public List<SearchHit> search(String query, int topK) {
        if (!config.isEnabled() || query == null || query.isBlank()) {
            return List.of();
        }
        int safeTopK = topK > 0 ? Math.min(topK, 20) : config.effectiveTopK();
        return snapshotRef.get().index().search(query, null, safeTopK, config.effectiveMinScore());
    }

    /**
     * 将命中片段拼装为受字符上限约束的 RAG 上下文块
     */
    public String formatContextForPrompt(List<SearchHit> hits) {
        if (hits == null || hits.isEmpty()) {
            return "";
        }
        int maxChars = config.effectiveMaxContextChars();
        StringBuilder sb = new StringBuilder();
        int idx = 1;
        for (SearchHit hit : hits) {
            String block = "[" + idx + "] (来源: " + hit.source() + ")\n" + hit.content().trim();
            if (!sb.isEmpty() && sb.length() + 2 + block.length() > maxChars) {
                int remaining = maxChars - sb.length() - 2;
                if (remaining >= 120) {
                    sb.append("\n\n").append(block, 0, remaining).append("...");
                }
                break;
            }
            if (sb.isEmpty() && block.length() > maxChars) {
                sb.append(block, 0, maxChars).append("...");
                break;
            }
            if (!sb.isEmpty()) {
                sb.append("\n\n");
            }
            sb.append(block);
            idx++;
        }
        return sb.toString();
    }

    /**
     * 仅在目录文件指纹发生变化时重建索引
     */
    public synchronized boolean reloadIfChanged() {
        if (!config.isEnabled()) {
            return false;
        }
        try {
            Path root = resolveDirectory();
            if (!Files.exists(root)) {
                if (!lastFingerprint.isEmpty()) {
                    reload();
                    return true;
                }
                return false;
            }
            String currentFingerprint = computeFingerprint(root);
            if (!currentFingerprint.equals(lastFingerprint)) {
                log.info("检测到知识库目录变动, 开始热重载: {}", root.toAbsolutePath());
                reload();
                return true;
            }
        } catch (Exception e) {
            log.warn("检测知识库目录变动失败: {}", e.getMessage());
        }
        return false;
    }

    /**
     * 强制全量扫描并重建知识库索引
     */
    public synchronized KnowledgeStatus reload() {
        Path root = resolveDirectory();
        if (!config.isEnabled()) {
            snapshotRef.set(Snapshot.empty());
            return getStatus();
        }
        if (!Files.exists(root) || !Files.isDirectory(root)) {
            lastFingerprint = "";
            long version = versionCounter.incrementAndGet();
            snapshotRef.set(new Snapshot(
                    Bm25KnowledgeIndex.empty(),
                    List.of(),
                    Map.of(),
                    TIME_FORMATTER.format(Instant.now()),
                    version
            ));
            log.warn("知识库目录不存在: {}", root.toAbsolutePath());
            return getStatus();
        }

        List<Path> files = scanSupportedFiles(root);
        String fingerprint = buildFingerprintFromFiles(root, files);

        List<KnowledgeChunk> allChunks = new ArrayList<>();
        List<String> indexedFiles = new ArrayList<>();
        Map<String, String> failedFiles = new LinkedHashMap<>();
        long maxBytes = config.effectiveMaxFileSizeBytes();

        for (Path file : files) {
            String relative = toRelativePath(root, file);
            try {
                long size = Files.size(file);
                if (size > maxBytes) {
                    String reason = "文件超过大小限制(" + config.getMaxFileSizeMb() + "MB)";
                    failedFiles.put(relative, reason);
                    log.warn("跳过知识库文件 {}: {}", relative, reason);
                    continue;
                }
                DocumentParser parser = parserByExtension.get(getExtension(file));
                if (parser == null) {
                    continue;
                }
                List<String> segments = parser.parse(file);
                List<KnowledgeChunk> chunks = TextChunker.chunk(
                        relative,
                        segments,
                        config.effectiveChunkSize(),
                        config.effectiveChunkOverlap()
                );
                if (chunks.isEmpty()) {
                    failedFiles.put(relative, "未提取到有效文本内容");
                    log.warn("知识库文件无有效文本: {}", relative);
                    continue;
                }
                allChunks.addAll(chunks);
                indexedFiles.add(relative);
            } catch (Exception e) {
                String reason = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                failedFiles.put(relative, reason);
                log.warn("解析知识库文件失败 {}: {}", relative, reason);
            }
        }

        Bm25KnowledgeIndex newIndex = Bm25KnowledgeIndex.build(allChunks);
        long version = versionCounter.incrementAndGet();
        String now = TIME_FORMATTER.format(Instant.now());
        snapshotRef.set(new Snapshot(
                newIndex,
                List.copyOf(indexedFiles),
                Collections.unmodifiableMap(failedFiles),
                now,
                version
        ));
        lastFingerprint = fingerprint;

        log.info("知识库加载完成 - 目录: {}, 已索引文件: {}, 分块数: {}, 跳过/失败: {}, 版本: {}",
                root.toAbsolutePath(), indexedFiles.size(), allChunks.size(), failedFiles.size(), version);
        return getStatus();
    }

    public KnowledgeStatus getStatus() {
        Snapshot snap = snapshotRef.get();
        return KnowledgeStatus.builder()
                .enabled(config.isEnabled())
                .directory(resolveDirectory().toAbsolutePath().normalize().toString())
                .indexVersion(snap.version())
                .fileCount(snap.indexedFiles().size())
                .chunkCount(snap.index().size())
                .lastReloadTime(snap.lastReloadTime())
                .indexedFiles(snap.indexedFiles())
                .failedFiles(snap.failedFiles())
                .build();
    }

    private void ensureDirectoryExists() {
        Path root = resolveDirectory();
        if (!Files.exists(root)) {
            try {
                Files.createDirectories(root);
                log.info("已自动创建知识库目录: {} (将 .txt/.md/.json/.csv/.pdf/.docx/.xlsx 放入即可生效)",
                        root.toAbsolutePath().normalize());
            } catch (IOException e) {
                log.warn("自动创建知识库目录失败 {}: {}", root.toAbsolutePath(), e.getMessage());
            }
        }
    }

    private Path resolveDirectory() {
        String dir = config.getDir();
        return Paths.get(dir == null || dir.isBlank() ? "./knowledge" : dir.trim());
    }

    private List<Path> scanSupportedFiles(Path root) {
        List<Path> result = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(root)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> !isHiddenFile(root, p))
                    .filter(p -> parserByExtension.containsKey(getExtension(p)))
                    .sorted(Comparator.comparing(p -> toRelativePath(root, p)))
                    .forEach(result::add);
        } catch (IOException e) {
            log.warn("扫描知识库目录失败 {}: {}", root.toAbsolutePath(), e.getMessage());
        }
        return result;
    }

    private String computeFingerprint(Path root) {
        return buildFingerprintFromFiles(root, scanSupportedFiles(root));
    }

    private String buildFingerprintFromFiles(Path root, List<Path> files) {
        StringBuilder sb = new StringBuilder();
        for (Path file : files) {
            try {
                sb.append(toRelativePath(root, file))
                        .append('|')
                        .append(Files.size(file))
                        .append('|')
                        .append(Files.getLastModifiedTime(file).toMillis())
                        .append('\n');
            } catch (IOException ignored) {
                sb.append(toRelativePath(root, file)).append("|err\n");
            }
        }
        return sb.toString();
    }

    private boolean isHiddenFile(Path root, Path file) {
        Path rel = root.relativize(file);
        for (Path part : rel) {
            String name = part.toString();
            if (name.startsWith(".") || name.startsWith("~$")) {
                return true;
            }
        }
        return false;
    }

    private String toRelativePath(Path root, Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    private String getExtension(Path file) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return "";
        }
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private record Snapshot(
            Bm25KnowledgeIndex index,
            List<String> indexedFiles,
            Map<String, String> failedFiles,
            String lastReloadTime,
            long version
    ) {
        static Snapshot empty() {
            return new Snapshot(Bm25KnowledgeIndex.empty(), List.of(), Map.of(), null, 0);
        }
    }

}
