package xyz.emqo.ocswebapi.knowledge.parser;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * 知识库文档解析器接口
 */
public interface DocumentParser {

    /**
     * 支持的小写扩展名集合(不含点, 如 "txt", "pdf")
     */
    Set<String> supportedExtensions();

    /**
     * 解析文件并返回逻辑文本段列表(每段可作为分块器的自然边界)
     */
    List<String> parse(Path file) throws IOException;

}
