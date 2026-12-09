package xyz.emqo.ocswebapi.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import xyz.emqo.ocswebapi.config.DeepSeekConfig;
import xyz.emqo.ocswebapi.dto.ApiResponse;
import xyz.emqo.ocswebapi.dto.SearchRequest;
import xyz.emqo.ocswebapi.knowledge.KnowledgeConfig;
import xyz.emqo.ocswebapi.knowledge.KnowledgeService;
import xyz.emqo.ocswebapi.knowledge.parser.PlainTextParser;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class AnswerServiceTest {

    @TempDir
    Path tempDir;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private DeepSeekConfig createDeepSeekConfig() {
        DeepSeekConfig config = new DeepSeekConfig();
        config.setKey("sk-test-key");
        config.setUrl("https://api.deepseek.test/chat/completions");
        config.setModel("deepseek-flash");
        config.setMaxRetries(1);
        config.setMaxConcurrency(4);
        return config;
    }

    private KnowledgeService createKnowledgeService() {
        KnowledgeConfig kbConfig = new KnowledgeConfig();
        kbConfig.setEnabled(true);
        kbConfig.setDir(tempDir.toString());
        kbConfig.setAutoReload(false);
        return new KnowledgeService(kbConfig, List.of(new PlainTextParser()));
    }

    @Test
    void injectsRagContextCachesAnswerAndInvalidatesAfterKbReload() throws Exception {
        Files.writeString(tempDir.resolve("course.txt"),
                "本公司内部代号为星辰计划，项目负责人是张三。",
                StandardCharsets.UTF_8);
        KnowledgeService kb = createKnowledgeService();
        kb.reload();

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        server.expect(once(), requestTo("https://api.deepseek.test/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string(containsString("星辰计划")))
                .andExpect(content().string(containsString("张三")))
                .andRespond(withSuccess("""
                        {"choices":[{"message":{"content":"张三"},"finish_reason":"stop"}],"usage":{"total_tokens":42}}
                        """, MediaType.APPLICATION_JSON));

        AnswerService service = new AnswerService(createDeepSeekConfig(), builder.build(), objectMapper, kb);

        SearchRequest req = new SearchRequest();
        req.setTitle("星辰计划的项目负责人是谁？");
        req.setType("completion");

        ApiResponse first = service.searchAnswer(req);
        assertEquals(1, first.getCode());
        assertEquals("张三", first.getData().getAnswer());

        // 同题(含多余空格)应命中缓存, 不再发请求
        SearchRequest duplicate = new SearchRequest();
        duplicate.setTitle("  星辰计划的项目负责人是谁？  ");
        duplicate.setType("completion");
        ApiResponse cached = service.searchAnswer(duplicate);
        assertEquals(1, cached.getCode());
        assertEquals("张三", cached.getData().getAnswer());
        server.verify();

        // 更新知识库并重载后, 缓存版本变化, 应重新调用模型
        Files.writeString(tempDir.resolve("course.txt"),
                "本公司内部代号为星辰计划，项目负责人已变更为李四。",
                StandardCharsets.UTF_8);
        kb.reload();

        server.reset();
        server.expect(once(), requestTo("https://api.deepseek.test/chat/completions"))
                .andExpect(content().string(containsString("李四")))
                .andRespond(withSuccess("""
                        {"choices":[{"message":{"content":"李四"},"finish_reason":"stop"}]}
                        """, MediaType.APPLICATION_JSON));

        ApiResponse afterReload = service.searchAnswer(req);
        assertEquals(1, afterReload.getCode());
        assertEquals("李四", afterReload.getData().getAnswer());
        server.verify();
    }

    @Test
    void retriesOn429AndSucceeds() {
        KnowledgeService kb = createKnowledgeService();
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        server.expect(once(), requestTo("https://api.deepseek.test/chat/completions"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":{\"message\":\"rate limit exceeded\"}}"));
        server.expect(once(), requestTo("https://api.deepseek.test/chat/completions"))
                .andRespond(withSuccess("""
                        {"choices":[{"message":{"content":"**A**"},"finish_reason":"stop"}]}
                        """, MediaType.APPLICATION_JSON));

        AnswerService service = new AnswerService(createDeepSeekConfig(), builder.build(), objectMapper, kb);
        SearchRequest req = new SearchRequest();
        req.setTitle("1+1=?");
        req.setType("single");
        req.setOptions("A. 2\nB. 3");

        ApiResponse resp = service.searchAnswer(req);
        assertEquals(1, resp.getCode());
        assertEquals("A", resp.getData().getAnswer());
        server.verify();
    }

    @Test
    void doesNotCacheBlankFormattedAnswer() {
        KnowledgeService kb = createKnowledgeService();
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        server.expect(once(), requestTo("https://api.deepseek.test/chat/completions"))
                .andRespond(withSuccess("""
                        {"choices":[{"message":{"content":"```\\n```"},"finish_reason":"stop"}]}
                        """, MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo("https://api.deepseek.test/chat/completions"))
                .andRespond(withSuccess("""
                        {"choices":[{"message":{"content":"正确"},"finish_reason":"stop"}]}
                        """, MediaType.APPLICATION_JSON));

        AnswerService service = new AnswerService(createDeepSeekConfig(), builder.build(), objectMapper, kb);
        SearchRequest req = new SearchRequest();
        req.setTitle("地球是圆的吗");
        req.setType("judgement");

        ApiResponse first = service.searchAnswer(req);
        assertEquals(0, first.getCode());

        ApiResponse second = service.searchAnswer(req);
        assertEquals(1, second.getCode());
        assertEquals("正确", second.getData().getAnswer());
        server.verify();
    }

    @Test
    void sendsMultimodalRequestWhenVisionEnabledAndSeparatesCacheByImage() {
        DeepSeekConfig config = createDeepSeekConfig();
        config.getVision().setEnabled(true);
        config.getVision().setUrl("https://api.vision.test/chat/completions");
        config.getVision().setKey("sk-vision-key");
        config.getVision().setModel("qwen-vl-max");

        KnowledgeService kb = createKnowledgeService();
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        String img1 = "data:image/png;base64,AAAA";
        String img2 = "data:image/png;base64,BBBB";

        server.expect(once(), requestTo("https://api.vision.test/chat/completions"))
                .andExpect(content().string(containsString("\"type\":\"image_url\"")))
                .andExpect(content().string(containsString(img1)))
                .andExpect(content().string(containsString("[图片1]")))
                .andRespond(withSuccess("""
                        {"choices":[{"message":{"content":"A"},"finish_reason":"stop"}]}
                        """, MediaType.APPLICATION_JSON));

        server.expect(once(), requestTo("https://api.vision.test/chat/completions"))
                .andExpect(content().string(containsString(img2)))
                .andRespond(withSuccess("""
                        {"choices":[{"message":{"content":"B"},"finish_reason":"stop"}]}
                        """, MediaType.APPLICATION_JSON));

        AnswerService service = new AnswerService(config, builder.build(), objectMapper, kb);

        SearchRequest req1 = new SearchRequest();
        req1.setTitle("求下图公式的值");
        req1.setSuggestionTitle("求下图公式的值 [图片1]");
        req1.setType("single");
        req1.setOptions("A. 1\nB. 2");
        req1.setImages(List.of(img1));

        ApiResponse r1 = service.searchAnswer(req1);
        assertEquals(1, r1.getCode());
        assertEquals("A", r1.getData().getAnswer());

        // 题干文字相同但图片不同, 不应命中旧缓存
        SearchRequest req2 = new SearchRequest();
        req2.setTitle("求下图公式的值");
        req2.setSuggestionTitle("求下图公式的值 [图片1]");
        req2.setType("single");
        req2.setOptions("A. 1\nB. 2");
        req2.setImages(List.of(img2));

        ApiResponse r2 = service.searchAnswer(req2);
        assertEquals(1, r2.getCode());
        assertEquals("B", r2.getData().getAnswer());
        server.verify();
    }

    @Test
    void fallsBackToTextWhenVisionDisabledEvenWithImages() {
        DeepSeekConfig config = createDeepSeekConfig();
        config.getVision().setEnabled(false);

        KnowledgeService kb = createKnowledgeService();
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        server.expect(once(), requestTo("https://api.deepseek.test/chat/completions"))
                .andExpect(content().string(containsString("求导数 [图片1]")))
                .andRespond(withSuccess("""
                        {"choices":[{"message":{"content":"2x"},"finish_reason":"stop"}]}
                        """, MediaType.APPLICATION_JSON));

        AnswerService service = new AnswerService(config, builder.build(), objectMapper, kb);
        SearchRequest req = new SearchRequest();
        req.setTitle("求导数 https://img.example.com/1.png");
        req.setSuggestionTitle("求导数 [图片1]");
        req.setType("completion");
        req.setImages(List.of("data:image/png;base64,CCCC"));

        ApiResponse resp = service.searchAnswer(req);
        assertEquals(1, resp.getCode());
        assertEquals("2x", resp.getData().getAnswer());
        server.verify();
    }

    @Test
    void retriesOnBlankContentAndSucceeds() {
        KnowledgeService kb = createKnowledgeService();
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        server.expect(once(), requestTo("https://api.deepseek.test/chat/completions"))
                .andRespond(withSuccess("""
                        {"choices":[{"message":{"content":""},"finish_reason":"stop"}]}
                        """, MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo("https://api.deepseek.test/chat/completions"))
                .andRespond(withSuccess("""
                        {"choices":[{"message":{"content":"厚德博学"},"finish_reason":"stop"}]}
                        """, MediaType.APPLICATION_JSON));

        AnswerService service = new AnswerService(createDeepSeekConfig(), builder.build(), objectMapper, kb);
        SearchRequest req = new SearchRequest();
        req.setTitle("你对校训有何感受?");
        req.setType("completion");

        ApiResponse resp = service.searchAnswer(req);
        assertEquals(1, resp.getCode());
        assertEquals("厚德博学", resp.getData().getAnswer());
        server.verify();
    }

    @Test
    void doesNotRetryOnContentFilter() {
        KnowledgeService kb = createKnowledgeService();
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        server.expect(once(), requestTo("https://api.deepseek.test/chat/completions"))
                .andRespond(withSuccess("""
                        {"choices":[{"message":{"content":""},"finish_reason":"content_filter"}]}
                        """, MediaType.APPLICATION_JSON));

        AnswerService service = new AnswerService(createDeepSeekConfig(), builder.build(), objectMapper, kb);
        SearchRequest req = new SearchRequest();
        req.setTitle("敏感测试");
        req.setType("completion");

        ApiResponse resp = service.searchAnswer(req);
        assertEquals(0, resp.getCode());
        assertEquals(true, resp.getMessage().contains("content_filter"));
        server.verify();
    }

}
