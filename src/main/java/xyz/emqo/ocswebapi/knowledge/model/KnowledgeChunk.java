package xyz.emqo.ocswebapi.knowledge.model;

/**
 * 知识库文档分块
 */
public record KnowledgeChunk(
        String source,
        int chunkIndex,
        String content
) {
}
