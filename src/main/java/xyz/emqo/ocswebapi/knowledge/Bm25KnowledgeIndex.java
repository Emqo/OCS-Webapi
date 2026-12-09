package xyz.emqo.ocswebapi.knowledge;

import xyz.emqo.ocswebapi.knowledge.model.KnowledgeChunk;
import xyz.emqo.ocswebapi.knowledge.model.SearchHit;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 不可变内存 BM25 倒排索引(支持无锁并发读取)
 */
public final class Bm25KnowledgeIndex {

    private static final double K1 = 1.5;
    private static final double B = 0.75;

    private final List<KnowledgeChunk> chunks;
    private final String[] normalizedChunks;
    private final int[] docLengths;
    private final double avgDocLength;
    private final Map<String, List<Posting>> invertedIndex;

    private Bm25KnowledgeIndex(
            List<KnowledgeChunk> chunks,
            String[] normalizedChunks,
            int[] docLengths,
            double avgDocLength,
            Map<String, List<Posting>> invertedIndex) {
        this.chunks = chunks;
        this.normalizedChunks = normalizedChunks;
        this.docLengths = docLengths;
        this.avgDocLength = avgDocLength;
        this.invertedIndex = invertedIndex;
    }

    public static Bm25KnowledgeIndex empty() {
        return new Bm25KnowledgeIndex(List.of(), new String[0], new int[0], 0.0, Map.of());
    }

    public static Bm25KnowledgeIndex build(List<KnowledgeChunk> inputChunks) {
        if (inputChunks == null || inputChunks.isEmpty()) {
            return empty();
        }
        List<KnowledgeChunk> chunks = List.copyOf(inputChunks);
        int n = chunks.size();
        String[] normalizedChunks = new String[n];
        int[] docLengths = new int[n];
        Map<String, List<Posting>> inverted = new HashMap<>();
        long totalLength = 0;

        for (int docId = 0; docId < n; docId++) {
            KnowledgeChunk chunk = chunks.get(docId);
            String fullText = chunk.source() + " " + chunk.content();
            normalizedChunks[docId] = Tokenizer.normalizeForPhrase(chunk.content());
            List<String> tokens = Tokenizer.tokenize(fullText);
            docLengths[docId] = tokens.size();
            totalLength += tokens.size();

            Map<String, Integer> tfMap = new HashMap<>();
            for (String token : tokens) {
                tfMap.merge(token, 1, Integer::sum);
            }
            for (Map.Entry<String, Integer> entry : tfMap.entrySet()) {
                inverted.computeIfAbsent(entry.getKey(), k -> new ArrayList<>())
                        .add(new Posting(docId, entry.getValue()));
            }
        }

        double avgDocLen = n == 0 ? 0.0 : (double) totalLength / n;
        return new Bm25KnowledgeIndex(chunks, normalizedChunks, docLengths, avgDocLen, inverted);
    }

    public int size() {
        return chunks.size();
    }

    /**
     * 检索最相关的 Top-K 片段
     *
     * @param title    主查询(题目, 权重 1.0)
     * @param options  辅助查询(选项, 权重 0.35, 可为空)
     * @param topK     返回条数上限
     * @param minScore 归一化得分阈值
     */
    public List<SearchHit> search(String title, String options, int topK, double minScore) {
        if (chunks.isEmpty() || topK <= 0) {
            return List.of();
        }
        Map<String, Double> queryWeights = buildQueryWeights(title, options);
        if (queryWeights.isEmpty()) {
            return List.of();
        }

        int docCount = chunks.size();
        double safeAvgLen = avgDocLength > 0 ? avgDocLength : 1.0;
        Map<Integer, Double> rawScores = new HashMap<>();
        double idealScore = 0.0;

        for (Map.Entry<String, Double> qEntry : queryWeights.entrySet()) {
            String term = qEntry.getKey();
            double weight = qEntry.getValue();
            List<Posting> postings = invertedIndex.get(term);
            int df = postings == null ? 0 : postings.size();
            double idf = Math.log(1.0 + (docCount - df + 0.5) / (df + 0.5));
            // 理想单次命中分数用于归一化, 保证不同语料规模下 minScore 稳定
            double unitIdeal = idf * (K1 + 1.0) / (1.0 + K1);
            idealScore += weight * unitIdeal;

            if (postings == null) {
                continue;
            }
            for (Posting posting : postings) {
                int tf = posting.tf();
                int docLen = docLengths[posting.docId()];
                double denom = tf + K1 * (1.0 - B + B * (docLen / safeAvgLen));
                double score = weight * idf * (tf * (K1 + 1.0)) / denom;
                rawScores.merge(posting.docId(), score, Double::sum);
            }
        }

        if (rawScores.isEmpty() || idealScore <= 0.0) {
            return List.of();
        }

        String normalizedTitle = Tokenizer.normalizeForPhrase(title);
        List<SearchHit> hits = new ArrayList<>();
        for (Map.Entry<Integer, Double> entry : rawScores.entrySet()) {
            int docId = entry.getKey();
            double normalizedScore = entry.getValue() / idealScore;
            normalizedScore += computePhraseBonus(normalizedTitle, normalizedChunks[docId]);
            if (normalizedScore >= minScore) {
                KnowledgeChunk chunk = chunks.get(docId);
                hits.add(new SearchHit(chunk.source(), chunk.chunkIndex(), roundScore(normalizedScore), chunk.content()));
            }
        }

        hits.sort(Comparator.comparingDouble(SearchHit::score).reversed()
                .thenComparing(SearchHit::source)
                .thenComparingInt(SearchHit::chunkIndex));
        return hits.size() > topK ? hits.subList(0, topK) : hits;
    }

    private Map<String, Double> buildQueryWeights(String title, String options) {
        Map<String, Double> weights = new LinkedHashMap<>();
        for (String token : Tokenizer.tokenize(title)) {
            // 双字词/英文词权重高于单字
            double w = token.length() >= 2 ? 1.5 : 1.0;
            weights.merge(token, w, Math::max);
        }
        if (options != null && !options.isBlank()) {
            for (String token : Tokenizer.tokenize(options)) {
                double w = token.length() >= 2 ? 0.5 : 0.3;
                weights.merge(token, w, Math::max);
            }
        }
        return weights;
    }

    private double computePhraseBonus(String normalizedTitle, String normalizedChunk) {
        if (normalizedTitle.length() < 4 || normalizedChunk.isEmpty()) {
            return 0.0;
        }
        if (normalizedChunk.contains(normalizedTitle)) {
            return 0.35;
        }
        // 长题干尝试检查前/中核心子串命中
        int window = Math.min(8, normalizedTitle.length());
        if (normalizedTitle.length() >= 8) {
            int step = Math.max(4, window / 2);
            for (int i = 0; i + window <= normalizedTitle.length(); i += step) {
                if (normalizedChunk.contains(normalizedTitle.substring(i, i + window))) {
                    return 0.15;
                }
            }
        }
        return 0.0;
    }

    private double roundScore(double score) {
        return Math.round(score * 10000.0) / 10000.0;
    }

    private record Posting(int docId, int tf) {
    }

}
