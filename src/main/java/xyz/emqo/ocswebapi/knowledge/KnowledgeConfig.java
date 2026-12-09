package xyz.emqo.ocswebapi.knowledge;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 本地文件夹知识库配置
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "knowledge")
public class KnowledgeConfig {

    /**
     * 是否启用本地知识库
     */
    private boolean enabled = true;

    /**
     * 知识库文件夹路径(相对运行目录或绝对路径)
     */
    private String dir = "./knowledge";

    /**
     * 是否自动监听目录变动并热重载
     */
    private boolean autoReload = true;

    /**
     * 目录变动检查间隔(秒)
     */
    private int reloadIntervalSeconds = 5;

    /**
     * 单个文本分块目标字符数
     */
    private int chunkSize = 500;

    /**
     * 相邻分块重叠字符数
     */
    private int chunkOverlap = 80;

    /**
     * 每次检索返回的最大片段数
     */
    private int topK = 4;

    /**
     * 最低相关性得分阈值
     */
    private double minScore = 0.15;

    /**
     * 注入 Prompt 的知识库上下文最大总字符数
     */
    private int maxContextChars = 2500;

    /**
     * 单个文件最大大小限制(MB)
     */
    private int maxFileSizeMb = 20;

    public int effectiveReloadIntervalSeconds() {
        return reloadIntervalSeconds > 0 ? reloadIntervalSeconds : 5;
    }

    public int effectiveChunkSize() {
        return chunkSize >= 100 ? chunkSize : 500;
    }

    public int effectiveChunkOverlap() {
        int size = effectiveChunkSize();
        if (chunkOverlap < 0) {
            return 0;
        }
        return Math.min(chunkOverlap, size / 2);
    }

    public int effectiveTopK() {
        return topK > 0 ? Math.min(topK, 20) : 4;
    }

    public double effectiveMinScore() {
        return Math.max(0.0, minScore);
    }

    public int effectiveMaxContextChars() {
        return maxContextChars >= 200 ? maxContextChars : 2500;
    }

    public long effectiveMaxFileSizeBytes() {
        int mb = maxFileSizeMb > 0 ? maxFileSizeMb : 20;
        return mb * 1024L * 1024L;
    }

}
