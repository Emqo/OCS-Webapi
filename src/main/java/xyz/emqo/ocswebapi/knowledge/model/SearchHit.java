package xyz.emqo.ocswebapi.knowledge.model;

/**
 * 知识库检索命中片段
 */
public record SearchHit(
        String source,
        int chunkIndex,
        double score,
        String content
) {
}
