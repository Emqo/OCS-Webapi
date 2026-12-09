package xyz.emqo.ocswebapi.knowledge.parser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * JSON 解析器(.json): 扁平化为可读文本条目, 兼容题库数组与嵌套对象
 */
@Component
@RequiredArgsConstructor
public class JsonDocumentParser implements DocumentParser {

    private final ObjectMapper objectMapper;

    @Override
    public Set<String> supportedExtensions() {
        return Set.of("json");
    }

    @Override
    public List<String> parse(Path file) throws IOException {
        String raw = TextEncodingHelper.readString(file);
        if (raw.isBlank()) {
            return List.of();
        }
        JsonNode root = objectMapper.readTree(raw);
        List<String> segments = new ArrayList<>();
        if (root.isArray()) {
            for (JsonNode item : root) {
                String text = flattenNode(item, "");
                if (!text.isBlank()) {
                    segments.add(text);
                }
            }
        } else {
            String text = flattenNode(root, "");
            if (!text.isBlank()) {
                segments.add(text);
            }
        }
        return segments;
    }

    private String flattenNode(JsonNode node, String prefix) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return "";
        }
        if (node.isValueNode()) {
            String val = node.asText().trim();
            if (val.isEmpty()) {
                return "";
            }
            return prefix.isEmpty() ? val : prefix + ": " + val;
        }
        StringBuilder sb = new StringBuilder();
        if (node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                String key = prefix.isEmpty() ? entry.getKey() : prefix + "." + entry.getKey();
                String part = flattenNode(entry.getValue(), key);
                if (!part.isBlank()) {
                    if (!sb.isEmpty()) {
                        sb.append('\n');
                    }
                    sb.append(part);
                }
            }
        } else if (node.isArray()) {
            for (JsonNode child : node) {
                String part = flattenNode(child, prefix);
                if (!part.isBlank()) {
                    if (!sb.isEmpty()) {
                        sb.append('\n');
                    }
                    sb.append(part);
                }
            }
        }
        return sb.toString().trim();
    }

}
