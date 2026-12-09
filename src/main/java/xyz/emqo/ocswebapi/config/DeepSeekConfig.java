/**
 * @Author: Emqo
 * @Date: 2026/11/09
 * @FileName: DeepSeekConfig
 * @Description: DeepSeek API 配置
 */
package xyz.emqo.ocswebapi.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Data
@Configuration
@ConfigurationProperties(prefix = "deepseek.api")
public class DeepSeekConfig {

    /**
     * DeepSeek API Key(platform.deepseek.com 申请)
     */
    private String key;

    /**
     * DeepSeek API 地址(OpenAI 兼容协议)
     */
    private String url = "https://api.deepseek.com/chat/completions";

    /**
     * 使用的模型名称: deepseek-flash / deepseek-v4-pro
     */
    private String model = "deepseek-flash";

    /**
     * 采样温度(thinking 模式下无效,不发送)
     */
    private Double temperature = 1.0;

    /**
     * 单次回答最大 token 数
     */
    private Integer maxTokens = 1024;

    /**
     * 是否开启深度思考模式(更准但更慢、更贵)
     */
    private boolean thinking = false;

    /**
     * 调用 DeepSeek 的响应超时(秒)
     */
    private int timeoutSeconds = 60;

    /**
     * 429 / 5xx / 瞬时网络错误最大重试次数
     */
    private int maxRetries = 2;

    /**
     * 上游 DeepSeek API 最大并发请求数(<=0 表示不限制)
     */
    private int maxConcurrency = 8;

    /**
     * 答案缓存配置
     */
    private Cache cache = new Cache();

    /**
     * 图片/公式多模态视觉配置(可选)
     */
    private Vision vision = new Vision();

    public int effectiveTimeoutSeconds() {
        return timeoutSeconds > 0 ? timeoutSeconds : 60;
    }

    public int effectiveMaxTokens() {
        return maxTokens != null && maxTokens > 0 ? maxTokens : 1024;
    }

    public int effectiveMaxRetries() {
        return Math.max(0, Math.min(maxRetries, 5));
    }

    @Data
    public static class Cache {

        /**
         * 是否启用内存答案缓存
         */
        private boolean enabled = true;

        /**
         * 缓存最大条目数
         */
        private long maxSize = 1000;

        /**
         * 缓存过期时间(小时)
         */
        private long expireHours = 24;

        public long effectiveMaxSize() {
            return maxSize > 0 ? maxSize : 1000;
        }

        public long effectiveExpireHours() {
            return expireHours > 0 ? expireHours : 24;
        }
    }

    @Data
    public static class Vision {

        /**
         * 是否启用图片/公式多模态看图解题(OpenAI 兼容 image_url 协议)
         */
        private boolean enabled = false;

        /**
         * 视觉模型 API 地址(留空则复用 deepseek.api.url)
         */
        private String url = "";

        /**
         * 视觉模型 API Key(留空则复用 deepseek.api.key)
         */
        private String key = "";

        /**
         * 视觉模型名称(留空则复用 deepseek.api.model)
         */
        private String model = "";

        /**
         * 单题最多发送给模型的图片数量上限
         */
        private int maxImages = 6;

        public String effectiveUrl(DeepSeekConfig root) {
            return url != null && !url.isBlank() ? url.trim() : root.getUrl();
        }

        public String effectiveKey(DeepSeekConfig root) {
            return key != null && !key.isBlank() ? key.trim() : root.getKey();
        }

        public String effectiveModel(DeepSeekConfig root) {
            return model != null && !model.isBlank() ? model.trim() : root.getModel();
        }

        public int effectiveMaxImages() {
            return maxImages > 0 ? Math.min(maxImages, 16) : 6;
        }
    }

}
