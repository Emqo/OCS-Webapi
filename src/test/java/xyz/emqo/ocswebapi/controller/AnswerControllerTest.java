package xyz.emqo.ocswebapi.controller;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "api.auth-token=secret-token-123",
        "knowledge.enabled=false"
})
class AnswerControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void healthEndpointBypassesAuth() throws Exception {
        mockMvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(content().string("OK"));
    }

    @Test
    void rejectsUnauthorizedRequestsWhenTokenConfigured() throws Exception {
        mockMvc.perform(get("/api/search").param("title", "测试"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(0));

        mockMvc.perform(get("/api/kb/status"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void acceptsQueryTokenAndReturnsUniformErrorOnMissingParamOrInvalidJson() throws Exception {
        mockMvc.perform(get("/api/search").param("token", "secret-token-123"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.message").value("缺少必填参数: title"));

        mockMvc.perform(post("/api/search")
                        .header("Authorization", "Bearer secret-token-123")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{invalid-json"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        mockMvc.perform(get("/api/kb/status")
                        .header("X-API-Key", "secret-token-123"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1))
                .andExpect(jsonPath("$.data.enabled").value(false));
    }

}
