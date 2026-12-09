package xyz.emqo.ocswebapi.knowledge.model;

import lombok.Builder;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * 知识库运行状态快照
 */
@Data
@Builder
public class KnowledgeStatus {

    private boolean enabled;
    private String directory;
    private long indexVersion;
    private int fileCount;
    private int chunkCount;
    private String lastReloadTime;
    private List<String> indexedFiles;
    private Map<String, String> failedFiles;

}
