/**
 * @Author: Emqo
 * @Date: 2026/11/09
 * @FileName: AnswerService
 * @Description: 搜题服务: 结合本地知识库 RAG 检索与多模态视觉并调用 DeepSeek / OpenAI 兼容 API 作答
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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * 搜题服务: 本地知识库 RAG 检索 + 多模态图片/公式支持 + DeepSeek/OpenAI 兼容 API 作答
 */
@Slf4j
@Service
public class AnswerService {

    private static final String DEFAULT_KEY_PLACEHOLDER = "REPLACE_WITH_YOUR_KEY";
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");
    private static final Pattern UNREPLACED_PLACEHOLDER = Pattern.compile("^\\$\\{[a-zA-Z0-9_]+}$");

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
            if (request == null || isBlankOrPlaceholder(request.getTitle()) && isBlankOrPlaceholder(request.getSuggestionTitle())) {
                return fail("题目内容不能为空");
            }

            List<String> validImages = extractValidImages(request.getImages());
            boolean useVision = shouldUseVision(validImages);
            EndpointTarget target = resolveEndpoint(useVision);

            if (isUnconfiguredKey(target.apiKey())) {
                return fail("未配置 DeepSeek API Key, 请在 application.yml 的 deepseek.api.key 中填入");
            }

            if (!validImages.isEmpty() && !useVision) {
                log.info("题目包含 {} 张图片, 未开启 deepseek.api.vision.enabled, 将以纯文本模式作答", validImages.size());
            }

            String type = normalizeType(request.getType());
            String effectiveTitle = resolveEffectiveTitle(request, !validImages.isEmpty());
            String effectiveOptions = resolveEffectiveOptions(request, !validImages.isEmpty());

            if (answerCache == null) {
                return fetchAndFormatAnswer(type, request.getTitle(), effectiveTitle, effectiveOptions,
                        useVision ? validImages : List.of(), target);
            }

            String cacheKey = buildCacheKey(type, effectiveTitle, effectiveOptions,
                    useVision ? validImages : List.of(), target);
            AtomicBoolean computed = new AtomicBoolean(false);
            ApiResponse response = answerCache.get(cacheKey, k -> {
                computed.set(true);
                return fetchAndFormatAnswer(type, request.getTitle(), effectiveTitle, effectiveOptions,
                        useVision ? validImages : List.of(), target);
            });
            if (!computed.get()) {
                log.info("缓存命中, 题目: {}", abbreviate(effectiveTitle, 80));
            }
            return response;

        } catch (Exception e) {
            log.error("搜索答案失败: {}", e.getMessage(), e);
            return fail("搜索失败: " + e.getMessage());
        }
    }

    private ApiResponse fetchAndFormatAnswer(
            String type,
            String displayQuestion,
            String effectiveTitle,
            String effectiveOptions,
            List<String> visionImages,
            EndpointTarget target) {
        List<SearchHit> hits = knowledgeService.search(effectiveTitle, effectiveOptions);
        String kbContext = knowledgeService.formatContextForPrompt(hits);
        if (!hits.isEmpty()) {
            log.info("知识库命中 {} 条片段(最高分: {}), 来源: {}",
                    hits.size(),
                    hits.get(0).score(),
                    hits.stream().map(SearchHit::source).distinct().toList());
        }

        List<DeepSeekRequest.Message> messages = buildMessages(type, effectiveTitle, effectiveOptions, kbContext, visionImages);
        String rawAnswer = callModelWithRetry(messages, target);
        String answer = AnswerFormatter.format(type, rawAnswer, effectiveOptions);
        if (answer.isBlank()) {
            throw new IllegalStateException("模型返回内容清洗后为空");
        }
        if (!answer.equals(rawAnswer)) {
            log.info("答案清洗完成 - 原始: {} -> 返回: {}", abbreviate(rawAnswer, 80), abbreviate(answer, 120));
        }

        String questionOut = !isBlankOrPlaceholder(displayQuestion) ? displayQuestion : effectiveTitle;
        return ApiResponse.builder()
                .code(1)
                .message("成功")
                .data(ApiResponse.ResponseData.builder()
                        .question(questionOut)
                        .answer(answer)
                        .build())
                .build();
    }

    private boolean shouldUseVision(List<String> validImages) {
        DeepSeekConfig.Vision vision = deepSeekConfig.getVision();
        return !validImages.isEmpty() && vision != null && vision.isEnabled();
    }

    private EndpointTarget resolveEndpoint(boolean useVision) {
        if (!useVision) {
            return new EndpointTarget(
                    deepSeekConfig.getUrl(),
                    deepSeekConfig.getKey(),
                    deepSeekConfig.getModel(),
                    deepSeekConfig.isThinking(),
                    false
            );
        }
        DeepSeekConfig.Vision vision = deepSeekConfig.getVision();
        String url = vision.effectiveUrl(deepSeekConfig);
        String key = vision.effectiveKey(deepSeekConfig);
        String model = vision.effectiveModel(deepSeekConfig);
        boolean sameAsMain = url.equals(deepSeekConfig.getUrl()) && model.equals(deepSeekConfig.getModel());
        return new EndpointTarget(url, key, model, sameAsMain && deepSeekConfig.isThinking(), true);
    }

    private List<String> extractValidImages(List<String> rawImages) {
        if (rawImages == null || rawImages.isEmpty()) {
            return List.of();
        }
        DeepSeekConfig.Vision vision = deepSeekConfig.getVision();
        int limit = vision != null ? vision.effectiveMaxImages() : 6;
        List<String> result = new ArrayList<>();
        for (String img : rawImages) {
            if (img == null || img.isBlank() || isPlaceholder(img)) {
                continue;
            }
            String trimmed = img.trim();
            String lower = trimmed.toLowerCase(Locale.ROOT);
            if (lower.startsWith("data:image/") || lower.startsWith("http://") || lower.startsWith("https://")) {
                result.add(trimmed);
                if (result.size() >= limit) {
                    break;
                }
            }
        }
        return result;
    }

    private String resolveEffectiveTitle(SearchRequest request, boolean hasImages) {
        if (hasImages && !isBlankOrPlaceholder(request.getSuggestionTitle())) {
            return request.getSuggestionTitle().trim();
        }
        if (!isBlankOrPlaceholder(request.getTitle())) {
            return request.getTitle().trim();
        }
        return request.getSuggestionTitle().trim();
    }

    private String resolveEffectiveOptions(SearchRequest request, boolean hasImages) {
        if (hasImages && !isBlankOrPlaceholder(request.getSuggestionOptions())) {
            return request.getSuggestionOptions().trim();
        }
        if (!isBlankOrPlaceholder(request.getOptions())) {
            return request.getOptions().trim();
        }
        return null;
    }

    /**
     * 归一化题目类型, 兼容 OCS 字符串枚举与数字形式
     */
    private String normalizeType(String raw) {
        if (raw == null || raw.isBlank() || isPlaceholder(raw)) {
            return "other";
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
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
     * 构建对话消息: system 严格约束输出格式, user 放参考资料(如有)、题目选项与多模态图片(如有)
     */
    List<DeepSeekRequest.Message> buildMessages(
            String type,
            String effectiveTitle,
            String effectiveOptions,
            String kbContext,
            List<String> visionImages) {
        String rule = switch (type) {
            case "single" -> "单选题: 只输出正确选项的字母(例如 A)。";
            case "multiple" -> "多选题: 只输出正确选项的字母, 多个选项用#号分隔(例如 A#C)。";
            case "judgement" -> "判断题: 只输出 正确 或 错误。";
            case "completion" -> "填空题: 只输出填入的答案本身; 如果有多个空, 用#号按顺序分隔(例如 甲#乙)。";
            default -> "只输出简短准确的答案本身。";
        };

        StringBuilder userText = new StringBuilder();
        if (kbContext != null && !kbContext.isBlank()) {
            userText.append("参考知识库资料(请优先依据以下资料作答; 若资料与题目无关或不足以确定答案, 再结合自身知识作答):\n")
                    .append(kbContext)
                    .append("\n\n---\n\n");
        }
        if (visionImages != null && !visionImages.isEmpty()) {
            userText.append("说明: 题目/选项中的 [图片1]、[图片2]... 按顺序对应下方附带的图片, 请仔细识别图片中的文字、图表或数学公式后再作答。\n");
        }
        userText.append("题目类型:").append(getTypeDescription(type)).append("\n");
        userText.append("题目:").append(effectiveTitle);
        if (effectiveOptions != null && !effectiveOptions.isBlank()) {
            userText.append("\n选项:\n").append(effectiveOptions);
        }

        Object userContent;
        if (visionImages != null && !visionImages.isEmpty()) {
            List<DeepSeekRequest.ContentPart> parts = new ArrayList<>(1 + visionImages.size());
            parts.add(DeepSeekRequest.ContentPart.text(userText.toString()));
            for (String img : visionImages) {
                parts.add(DeepSeekRequest.ContentPart.imageUrl(img));
            }
            userContent = parts;
        } else {
            userContent = userText.toString();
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
                .content(userContent)
                .build());
        return messages;
    }

    /**
     * 带并发控制与指数退避重试的模型 API 调用
     */
    private String callModelWithRetry(List<DeepSeekRequest.Message> messages, EndpointTarget target) {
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
                    return callModelApiOnce(messages, target);
                } catch (RetryableApiException e) {
                    lastException = e;
                    if (attempt < maxRetries) {
                        long backoffMs = 500L * (1L << attempt);
                        log.warn("模型 API 瞬时失败({}), {}ms 后进行第 {}/{} 次重试",
                                e.getMessage(), backoffMs, attempt + 1, maxRetries);
                        sleepBackoff(backoffMs);
                    }
                }
            }
            throw lastException != null ? lastException : new RuntimeException("模型 API 调用失败");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("请求被中断", e);
        } finally {
            if (acquired) {
                concurrencySemaphore.release();
            }
        }
    }

    private String callModelApiOnce(List<DeepSeekRequest.Message> messages, EndpointTarget target) {
        DeepSeekRequest.DeepSeekRequestBuilder builder = DeepSeekRequest.builder()
                .model(target.model())
                .messages(messages)
                .maxTokens(deepSeekConfig.effectiveMaxTokens())
                .stream(false);
        if (target.thinking()) {
            builder.thinking(DeepSeekRequest.Thinking.builder().type("enabled").build());
        } else {
            builder.temperature(deepSeekConfig.getTemperature());
        }
        DeepSeekRequest request = builder.build();

        if (log.isDebugEnabled() && !target.vision()) {
            try {
                log.debug("调用模型 API, 请求体: {}", objectMapper.writeValueAsString(request));
            } catch (Exception ignored) {
                // 仅调试日志, 忽略序列化异常
            }
        }

        long startMs = System.currentTimeMillis();
        DeepSeekResponse response;
        try {
            response = restClient.post()
                    .uri(target.url())
                    .header("Authorization", "Bearer " + target.apiKey().trim())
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
            throw new RetryableApiException("API 网络或超时异常: " + e.getMessage(), e);
        }

        if (response == null || response.getChoices() == null || response.getChoices().isEmpty()
                || response.getChoices().get(0).getMessage() == null) {
            throw new RetryableApiException("API调用返回为空(无有效 choices)", null);
        }

        DeepSeekResponse.Choice choice = response.getChoices().get(0);
        String content = choice.getMessage().getContent();
        String finishReason = choice.getFinishReason();
        if (content == null || content.isBlank()) {
            if ("content_filter".equalsIgnoreCase(finishReason)) {
                throw new RuntimeException("模型拒绝作答: 触发内容安全过滤(content_filter)");
            }
            boolean hasReasoning = choice.getMessage().getReasoningContent() != null
                    && !choice.getMessage().getReasoningContent().isBlank();
            if ("length".equalsIgnoreCase(finishReason) && hasReasoning) {
                throw new RetryableApiException(
                        "思考过程耗尽 max_tokens 导致正文为空(finish_reason=length, 建议调大 deepseek.api.max-tokens)", null);
            }
            throw new RetryableApiException("API返回正文为空(finish_reason=" + finishReason + ")", null);
        }

        long costMs = System.currentTimeMillis() - startMs;
        Integer totalTokens = response.getUsage() != null ? response.getUsage().getTotalTokens() : null;
        log.info("模型作答完成 - model: {}, vision: {}, 耗时: {}ms, tokens: {}, finish_reason: {}, 原始答案: {}",
                target.model(), target.vision(), costMs, totalTokens, finishReason,
                abbreviate(content.trim(), 120));
        if ("length".equals(finishReason)) {
            log.warn("回答因达到 max_tokens 上限被截断, 可调大 deepseek.api.max-tokens");
        }

        return content.trim();
    }

    /**
     * 使用 Jackson 解析 OpenAI 风格错误响应
     */
    private String extractApiError(RestClientResponseException e) {
        try {
            String rawBody = e.getResponseBodyAsString();
            if (!rawBody.isBlank()) {
                DeepSeekResponse body = objectMapper.readValue(rawBody, DeepSeekResponse.class);
                if (body != null && body.getError() != null && body.getError().getMessage() != null) {
                    return "API错误: " + body.getError().getMessage();
                }
            }
        } catch (Exception ignored) {
            // 非 JSON 错误体, 回退到状态码
        }
        return "API调用失败: HTTP " + e.getStatusCode().value();
    }

    /**
     * 构建缓存 key: 知识库版本|模型|思考开关|题型|规范化题目|规范化选项|图片指纹
     */
    private String buildCacheKey(
            String type,
            String effectiveTitle,
            String effectiveOptions,
            List<String> visionImages,
            EndpointTarget target) {
        String title = normalizeCacheText(effectiveTitle);
        String options = normalizeCacheText(effectiveOptions);
        String imageDigest = computeImagesDigest(visionImages);
        return knowledgeService.getIndexVersion()
                + "|" + target.model()
                + "|" + target.thinking()
                + "|" + target.vision()
                + "|" + type
                + "|" + title
                + "|" + options
                + "|" + imageDigest;
    }

    private String computeImagesDigest(List<String> images) {
        if (images == null || images.isEmpty()) {
            return "";
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String img : images) {
                digest.update(img.getBytes(StandardCharsets.UTF_8));
                digest.update((byte) '\n');
            }
            return HexFormat.of().formatHex(digest.digest(), 0, 12);
        } catch (Exception e) {
            return String.valueOf(images.hashCode());
        }
    }

    private boolean isUnconfiguredKey(String key) {
        return key == null || key.isBlank() || DEFAULT_KEY_PLACEHOLDER.equals(key.trim());
    }

    private boolean isBlankOrPlaceholder(String text) {
        return text == null || text.isBlank() || isPlaceholder(text);
    }

    private boolean isPlaceholder(String text) {
        return UNREPLACED_PLACEHOLDER.matcher(text.trim()).matches();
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

    private record EndpointTarget(String url, String apiKey, String model, boolean thinking, boolean vision) {
    }

    private static final class RetryableApiException extends RuntimeException {
        RetryableApiException(String message, Throwable cause) {
            super(message, cause);
        }
    }

}
