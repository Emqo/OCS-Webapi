package xyz.emqo.ocswebapi.knowledge;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 轻量级中英文混合分词器(零外部词典依赖):
 * <ul>
 *     <li>英文与数字按词边界提取并转小写</li>
 *     <li>连续汉字提取单字 + 双字 Bigram, 兼顾召回率与短语精确度</li>
 * </ul>
 */
public final class Tokenizer {

    private static final Set<String> STOP_WORDS = Set.of(
            "的", "了", "在", "是", "和", "与", "或", "及", "为", "之", "于", "中", "对", "把", "被",
            "这", "那", "其", "它", "他", "她", "们", "有", "无", "不", "也", "都", "就", "而", "但",
            "等", "以", "从", "到", "由", "向", "给", "用", "可", "能", "会", "要", "应", "该", "将",
            "什么", "哪些", "下列", "以下", "关于", "属于", "正确", "错误", "说法", "选项", "题目",
            "the", "a", "an", "of", "to", "in", "is", "are", "was", "were", "be", "and", "or",
            "for", "on", "at", "by", "with", "as", "it", "this", "that", "from"
    );

    private Tokenizer() {
    }

    public static List<String> tokenize(String text) {
        List<String> tokens = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return tokens;
        }

        int len = text.length();
        StringBuilder wordBuf = new StringBuilder();
        StringBuilder cjkBuf = new StringBuilder();

        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (isAsciiWordChar(c)) {
                flushCjk(cjkBuf, tokens);
                wordBuf.append(Character.toLowerCase(c));
            } else if (isCjk(c)) {
                flushWord(wordBuf, tokens);
                cjkBuf.append(c);
            } else {
                flushWord(wordBuf, tokens);
                flushCjk(cjkBuf, tokens);
            }
        }
        flushWord(wordBuf, tokens);
        flushCjk(cjkBuf, tokens);
        return tokens;
    }

    /**
     * 提取用于短语精确匹配的规范化文本(去空白与标点, 英文转小写)
     */
    public static String normalizeForPhrase(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isAsciiWordChar(c)) {
                sb.append(Character.toLowerCase(c));
            } else if (isCjk(c)) {
                sb.append(c);
            }
        }
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    private static void flushWord(StringBuilder buf, List<String> tokens) {
        if (buf.isEmpty()) {
            return;
        }
        String word = buf.toString();
        buf.setLength(0);
        if (word.length() >= 2 && !STOP_WORDS.contains(word)) {
            tokens.add(word);
        } else if (word.length() == 1 && Character.isDigit(word.charAt(0))) {
            tokens.add(word);
        }
    }

    private static void flushCjk(StringBuilder buf, List<String> tokens) {
        if (buf.isEmpty()) {
            return;
        }
        String run = buf.toString();
        buf.setLength(0);
        int len = run.length();
        for (int i = 0; i < len; i++) {
            String uni = run.substring(i, i + 1);
            if (!STOP_WORDS.contains(uni)) {
                tokens.add(uni);
            }
            if (i + 1 < len) {
                String bi = run.substring(i, i + 2);
                if (!STOP_WORDS.contains(bi)) {
                    tokens.add(bi);
                }
            }
        }
    }

    private static boolean isAsciiWordChar(char c) {
        return (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || c == '_';
    }

    private static boolean isCjk(char c) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(c);
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS;
    }

}
