package xyz.emqo.ocswebapi.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.Arrays;
import java.util.List;

/**
 * 接口安全与跨域配置
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "api")
public class ApiConfig {

    /**
     * 可选接口访问密钥(留空表示不启用鉴权)
     */
    private String authToken = "";

    /**
     * 允许跨域的来源列表(逗号分隔, 默认 *)
     */
    private String corsAllowedOrigins = "*";

    public boolean isAuthEnabled() {
        return authToken != null && !authToken.isBlank();
    }

    public String[] resolveAllowedOriginPatterns() {
        if (corsAllowedOrigins == null || corsAllowedOrigins.isBlank()) {
            return new String[]{"*"};
        }
        List<String> origins = Arrays.stream(corsAllowedOrigins.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
        return origins.isEmpty() ? new String[]{"*"} : origins.toArray(String[]::new);
    }

}
