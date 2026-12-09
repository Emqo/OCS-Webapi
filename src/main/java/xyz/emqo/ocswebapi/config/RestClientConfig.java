package xyz.emqo.ocswebapi.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * DeepSeek API HTTP 客户端配置(基于 Spring Boot 内置 RestClient + JDK HttpClient)
 */
@Configuration
public class RestClientConfig {

    @Bean
    public RestClient deepSeekRestClient(DeepSeekConfig deepSeekConfig) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(deepSeekConfig.effectiveTimeoutSeconds()));
        return RestClient.builder()
                .requestFactory(requestFactory)
                .build();
    }

}
