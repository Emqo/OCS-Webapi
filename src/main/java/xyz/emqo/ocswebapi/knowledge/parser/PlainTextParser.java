package xyz.emqo.ocswebapi.knowledge.parser;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 纯文本与 Markdown 解析器(.txt / .md)
 */
@Component
public class PlainTextParser implements DocumentParser {

    private static final Pattern PARAGRAPH_SPLIT = Pattern.compile("\\R[ \\t]*\\R+");

    @Override
    public Set<String> supportedExtensions() {
        return Set.of("txt", "md", "markdown");
    }

    @Override
    public List<String> parse(Path file) throws IOException {
        String raw = TextEncodingHelper.readString(file);
        if (raw.isBlank()) {
            return List.of();
        }
        List<String> paragraphs = new ArrayList<>();
        for (String part : PARAGRAPH_SPLIT.split(raw)) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                paragraphs.add(trimmed);
            }
        }
        return paragraphs;
    }

}
