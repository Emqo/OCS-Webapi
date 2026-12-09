package xyz.emqo.ocswebapi.knowledge;

import xyz.emqo.ocswebapi.knowledge.model.KnowledgeChunk;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 智能文本分块器: 优先按自然段落/句子切分, 超长文本按滑动窗口保留重叠上下文
 */
public final class TextChunker {

    private static final Pattern SENTENCE_SPLIT = Pattern.compile("(?<=[。！？!?.；;\\n])");

    private TextChunker() {
    }

    public static List<KnowledgeChunk> chunk(String source, List<String> segments, int chunkSize, int chunkOverlap) {
        if (segments == null || segments.isEmpty()) {
            return List.of();
        }
        int safeSize = Math.max(100, chunkSize);
        int safeOverlap = Math.max(0, Math.min(chunkOverlap, safeSize / 2));

        List<String> normalizedUnits = new ArrayList<>();
        for (String segment : segments) {
            if (segment == null || segment.isBlank()) {
                continue;
            }
            String trimmed = segment.trim();
            if (trimmed.length() <= safeSize) {
                normalizedUnits.add(trimmed);
            } else {
                splitLargeSegment(trimmed, safeSize, safeOverlap, normalizedUnits);
            }
        }

        List<KnowledgeChunk> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int chunkIndex = 0;

        for (String unit : normalizedUnits) {
            if (!current.isEmpty() && current.length() + 1 + unit.length() > safeSize) {
                chunks.add(new KnowledgeChunk(source, chunkIndex++, current.toString().trim()));
                String tail = extractOverlapTail(current.toString(), safeOverlap);
                current.setLength(0);
                if (!tail.isEmpty() && tail.length() + 1 + unit.length() <= safeSize) {
                    current.append(tail).append('\n');
                }
            }
            if (!current.isEmpty() && current.charAt(current.length() - 1) != '\n') {
                current.append('\n');
            }
            current.append(unit);
        }

        if (!current.isEmpty()) {
            String content = current.toString().trim();
            if (!content.isEmpty()) {
                chunks.add(new KnowledgeChunk(source, chunkIndex, content));
            }
        }
        return chunks;
    }

    private static void splitLargeSegment(String segment, int maxSize, int overlap, List<String> out) {
        String[] sentences = SENTENCE_SPLIT.split(segment);
        StringBuilder buffer = new StringBuilder();
        for (String sentence : sentences) {
            String s = sentence.trim();
            if (s.isEmpty()) {
                continue;
            }
            if (s.length() > maxSize) {
                if (!buffer.isEmpty()) {
                    out.add(buffer.toString().trim());
                    buffer.setLength(0);
                }
                int step = Math.max(1, maxSize - overlap);
                for (int start = 0; start < s.length(); start += step) {
                    int end = Math.min(s.length(), start + maxSize);
                    out.add(s.substring(start, end).trim());
                    if (end == s.length()) {
                        break;
                    }
                }
                continue;
            }
            if (!buffer.isEmpty() && buffer.length() + s.length() > maxSize) {
                out.add(buffer.toString().trim());
                String tail = extractOverlapTail(buffer.toString(), overlap);
                buffer.setLength(0);
                if (!tail.isEmpty() && tail.length() + s.length() <= maxSize) {
                    buffer.append(tail);
                }
            }
            buffer.append(s);
        }
        if (!buffer.isEmpty()) {
            out.add(buffer.toString().trim());
        }
    }

    private static String extractOverlapTail(String text, int overlap) {
        if (overlap <= 0 || text.isEmpty()) {
            return "";
        }
        String trimmed = text.trim();
        if (trimmed.length() <= overlap) {
            return trimmed;
        }
        return trimmed.substring(trimmed.length() - overlap).trim();
    }

}
