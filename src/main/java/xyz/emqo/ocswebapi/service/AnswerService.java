/**
 * @Author: Emqo
 * @Date: 2026/11/09
 * @FileName: AnswerService
 * @Description: 搜题服务: 结合本地知识库 RAG 检索并调用 DeepSeek API 作答
 */
package xyz.emqo.ocswebapi.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import xyz.emqo.ocswebapi.config.DeepSeekConfig;
import xyz.emqo.ocswebapi.dto.ApiResponse;
import xyz.emqo.ocswebapi.dto.DeepSeekRequest;
import xyz.emqo.ocswebapi.dto.DeepSeekResponse;
import xyz.emqo.ocswebapi.dto.SearchRequest;
import xyz.emqo.ocswebapi.knowledge.KnowledgeService;
import xyz.emqo.ocswebapi.knowledge.model.SearchHit;
import xyz.emqo.ocswebapi.util.AnswerFormatter;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * 搜题服务: 本地知识库 RAG 检索 + DeepSeek 官方 API(OpenAI 兼容协议)作答
 */
@Slf4j
@Service
public class AnswerService {

    private static final String DEFAULT_KEY_PLACEHOLDER = "REPLACE_WITH_YOUR_KEY";
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");

    private final DeepSeekConfig deepSeekConfig;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final KnowledgeService knowledgeService;
    private final Cache<String, ApiResponse> answerCache;
    private final Semaphore concurrencySemaphore;

    public AnswerService(
            DeepSeekConfig deepSeekConfig,
            RestClient deepSeekRestClient,
            ObjectMapper objectMapper,
            KnowledgeService knowledgeService) {
        this.deepSeekConfig = deepSeekConfig;
        this.restClient = deepSeekRestClient;
        this.objectMapper = objectMapper;
        this.knowledgeService = knowledgeService;

        DeepSeekConfig.Cache cacheConfig = deepSeekConfig.getCache();
        this.answerCache = cacheConfig != null && cacheConfig.isEnabled()
                ? Caffeine.newBuilder()
                        .maximumSize(cacheConfig.effectiveMaxSize())
                        .expireAfterWrite(Duration.ofHours(cacheConfig.effectiveExpireHours()))
                        .build()
                : null;

        int maxConcurrency = deepSeekConfig.getMaxConcurrency();
        this.concurrencySemaphore = maxConcurrency > 0 ? new Semaphore(maxConcurrency) : null;
    }

    /**
     * 搜索答案
     */
    public ApiResponse searchAnswer(SearchRequest request) {
        try {
            if (request == null || request.getTitle() == null || request.getTitle().isBlank()) {
                return fail("题目内容不能为空");
            }
            if (deepSeekConfig.getKey() == null || deepSeekConfig.getKey().isBlank()
                    || DEFAULT_KEY_PLACEHOLDER.equals(deepSeekConfig.getKey().trim())) {
                return fail("未配置 DeepSeek API Key, 请在 application.yml 的 deepseek.api.key 中填入");
            }

            String type = normalizeType(request.getType());
            if (answerCache == null) {
                return fetchAndFormatAnswer(type, request);
            }

            String cacheKey = buildCacheKey(type, request);
            AtomicBoolean computed = new AtomicBoolean(false);
            ApiResponse response = answerCache.get(cacheKey, k -> {
                computed.set(true);
                return fetchAndFormatAnswer(type, request);
            });
            if (!computed.get()) {
                log.info("缓存命中, 题目: {}", abbreviate(request.getTitle(), 80));
            }
            return response;

        } catch (Exception e) {
            log.error("搜索答案失败: {}", e.getMessage(), e);
            return fail("搜索失败: " + e.getMessage());
        }
    }

    private ApiResponse fetchAndFormatAnswer(String type, SearchRequest request) {
        List<SearchHit> hits = knowledgeService.search(request.getTitle(), request.getOptions());
        String kbContext = knowledgeService.formatContextForPrompt(hits);
        if (!hits.isEmpty()) {
            log.info("知识库命中 {} 条片段(最高分: {}), 来源: {}",
                    hits.size(),
                    hits.get(0).score(),
                    hits.stream().map(SearchHit::source).distinct().toList());
        }

        String rawAnswer = callDeepSeekWithRetry(buildMessages(type, request, kbContext));
        String answer = AnswerFormatter.format(type, rawAnswer, request.getOptions());
        if (answer.isBlank()) {
            throw new IllegalStateException("模型返回内容清洗后为空");
        }
        log.debug("清洗后的答案: {}", answer);

        return ApiResponse.builder()
                .code(1)
                .message("成功")
                .data(ApiResponse.ResponseData.builder()
                        .question(request.getTitle())
                        .answer(answer)
                        .build())
                .build();
    }

    /**
     * 归一化题目类型, 兼容 OCS 字符串枚举与数字形式
     */
    private String normalizeType(String raw) {
        if (raw == null || raw.isBlank()) {
            return "other";
        }
        return switch (raw.trim().toLowerCase()) {
            case "single", "1", "单选", "单选题" -> "single";
            case "multiple", "2", "多选", "多选题" -> "multiple";
            case "judgement", "judge", "3", "判断", "判断题" -> "judgement";
            case "completion", "4", "填空", "填空题", "简答", "简答题" -> "completion";
            default -> "other";
        };
    }

    private String getTypeDescription(String type) {
        return switch (type) {
            case "single" -> "单选题";
            case "multiple" -> "多选题";
            case "judgement" -> "判断题";
            case "completion" -> "填空题";
            default -> "其他";
        };
    }

    /**
     * 构建对话消息: system 严格约束输出格式, user 放参考资料(如有)与题目选项
     */
    List<DeepSeekRequest.Message> buildMessages(String type, SearchRequest request, String kbContext) {
        String rule = switch (type) {
            case "single" -> "单选题: 只输出正确选项的字母(例如 A)。";
            case "multiple" -> "多选题: 只输出正确选项的字母, 多个选项用#号分隔(例如 A#C)。";
            case "judgement" -> "判断题: 只输出 正确 或 错误。";
            case "completion" -> "填空题: 只输出填入的答案本身; 如果有多个空, 用#号按顺序分隔(例如 甲#乙)。";
            default -> "只输出简短准确的答案本身。";
        };

        StringBuilder user = new StringBuilder();
        if (kbContext != null && !kbContext.isBlank()) {
            user.append("参考知识库资料(请优先依据以下资料作答; 若资料与题目无关或不足以确定答案, 再结合自身知识作答):\n")
                    .append(kbContext)
                    .append("\n\n---\n\n");
        }
        user.append("题目类型:").append(getTypeDescription(type)).append("\n");
        user.append("题目:").append(request.getTitle().trim());
        if (request.getOptions() != null && !request.getOptions().isBlank()) {
            user.append("\n选项:\n").append(request.getOptions().trim());
        }

        List<DeepSeekRequest.Message> messages = new ArrayList<>();
        messages.add(DeepSeekRequest.Message.builder()
                .role("system")
                .content("你是一个网课题库答题助手。" + rule
                        + " 只输出最终答案, 不解释、不重复题目、不加引号、不加\"答案:\"前缀。"
                        + " 输出纯文本, 禁止任何 Markdown 语法(加粗、标题、列表、代码、表格), 不要换行。"
                        + " 注意: # 仅用于分隔多个答案, 不要用作 Markdown 标题。")
                .build());
        messages.add(DeepSeekRequest.Message.builder()
                .role("user")
                .content(user.toString())
                .build());
        return messages;
    }

    /**
     * 带并发控制与指数退避重试的 DeepSeek API 调用
     */
    private String callDeepSeekWithRetry(List<DeepSeekRequest.Message> messages) {
        boolean acquired = false;
        try {
            if (concurrencySemaphore != null) {
                concurrencySemaphore.acquire();
                acquired = true;
            }
            int maxRetries = deepSeekConfig.effectiveMaxRetries();
            RuntimeException lastException = null;
            for (int attempt = 0; attempt <= maxRetries; attempt++) {
                try {
                    return callDeepSeekApiOnce(messages);
                } catch (RetryableApiException e) {
                    lastException = e;
                    if (attempt < maxRetries) {
                        long backoffMs = 500L * (1L << attempt);
                        log.warn("DeepSeek API 瞬时失败({}), {}ms 后进行第 {}/{} 次重试",
                                e.getMessage(), backoffMs, attempt + 1, maxRetries);
                        sleepBackoff(backoffMs);
                    }
                }
            }
            throw lastException != null ? lastException : new RuntimeException("DeepSeek API 调用失败");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("请求被中断", e);
        } finally {
            if (acquired) {
                concurrencySemaphore.release();
            }
        }
    }

    private String callDeepSeekApiOnce(List<DeepSeekRequest.Message> messages) {
        DeepSeekRequest.DeepSeekRequestBuilder builder = DeepSeekRequest.builder()
                .model(deepSeekConfig.getModel())
                .messages(messages)
                .maxTokens(deepSeekConfig.effectiveMaxTokens())
                .stream(false);
        if (deepSeekConfig.isThinking()) {
            builder.thinking(DeepSeekRequest.Thinking.builder().type("enabled").build());
        } else {
            builder.temperature(deepSeekConfig.getTemperature());
        }
        DeepSeekRequest request = builder.build();

        if (log.isDebugEnabled()) {
            try {
                log.debug("调用DeepSeek API, 请求体: {}", objectMapper.writeValueAsString(request));
            } catch (Exception ignored) {
                // 仅调试日志, 忽略序列化异常
            }
        }

        long startMs = System.currentTimeMillis();
        DeepSeekResponse response;
        try {
            response = restClient.post()
                    .uri(deepSeekConfig.getUrl())
                    .header("Authorization", "Bearer " + deepSeekConfig.getKey().trim())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(DeepSeekResponse.class);
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            String errMsg = extractApiError(e);
            if (status == 429 || status >= 500) {
                throw new RetryableApiException(errMsg, e);
            }
            throw new RuntimeException(errMsg, e);
        } catch (ResourceAccessException e) {
            throw new RetryableApiException("DeepSeek API 网络或超时异常: " + e.getMessage(), e);
        }

        if (response == null || response.getChoices() == null || response.getChoices().isEmpty()
                || response.getChoices().get(0).getMessage() == null
                || response.getChoices().get(0).getMessage().getContent() == null
                || response.getChoices().get(0).getMessage().getContent().isBlank()) {
            throw new RuntimeException("API调用失败或返回为空");
        }

        DeepSeekResponse.Choice choice = response.getChoices().get(0);
        long costMs = System.currentTimeMillis() - startMs;
        Integer totalTokens = response.getUsage() != null ? response.getUsage().getTotalTokens() : null;
        log.info("DeepSeek作答完成 - model: {}, 耗时: {}ms, tokens: {}, finish_reason: {}, 答案: {}",
                deepSeekConfig.getModel(), costMs, totalTokens, choice.getFinishReason(),
                abbreviate(choice.getMessage().getContent().trim(), 120));
        if ("length".equals(choice.getFinishReason())) {
            log.warn("回答因达到 max_tokens 上限被截断, 可调大 deepseek.api.max-tokens");
        }

        return choice.getMessage().getContent().trim();
    }

    /**
     * 使用 Jackson 解析 DeepSeek 的 OpenAI 风格错误响应
     */
    private String extractApiError(RestClientResponseException e) {
        try {
            String rawBody = e.getResponseBodyAsString();
            if (!rawBody.isBlank()) {
                DeepSeekResponse body = objectMapper.readValue(rawBody, DeepSeekResponse.class);
                if (body != null && body.getError() != null && body.getError().getMessage() != null) {
                    return "DeepSeek API错误: " + body.getError().getMessage();
                }
            }
        } catch (Exception ignored) {
            // 非 JSON 错误体, 回退到状态码
        }
        return "DeepSeek API调用失败: HTTP " + e.getStatusCode().value();
    }

    /**
     * 构建缓存 key: 知识库版本|模型|思考开关|题型|规范化题目|规范化选项
     */
    private String buildCacheKey(String type, SearchRequest request) {
        String title = normalizeCacheText(request.getTitle());
        String options = normalizeCacheText(request.getOptions());
        return knowledgeService.getIndexVersion()
                + "|" + deepSeekConfig.getModel()
                + "|" + deepSeekConfig.isThinking()
                + "|" + type
                + "|" + title
                + "|" + options;
    }

    private String normalizeCacheText(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        return MULTI_SPACE.matcher(text.replace('　', ' ').trim()).replaceAll(" ");
    }

    private String abbreviate(String text, int maxLen) {
        if (text == null || text.length() <= maxLen) {
            return text;
        }
        return text.substring(0, maxLen) + "...";
    }

    private void sleepBackoff(long millis) throws InterruptedException {
        Thread.sleep(millis);
    }

    private ApiResponse fail(String message) {
        return ApiResponse.builder().code(0).message(message).build();
    }

    private static final class RetryableApiException extends RuntimeException {
        RetryableApiException(String message, Throwable cause) {
            super(message, cause);
        }
    }

}
