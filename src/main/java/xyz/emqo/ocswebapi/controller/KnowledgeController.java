package xyz.emqo.ocswebapi.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.emqo.ocswebapi.knowledge.KnowledgeService;
import xyz.emqo.ocswebapi.knowledge.model.KnowledgeStatus;
import xyz.emqo.ocswebapi.knowledge.model.SearchHit;

import java.util.List;
import java.util.Map;

/**
 * 知识库状态、热重载与检索调试接口
 */
@RestController
@RequestMapping("/api/kb")
@RequiredArgsConstructor
public class KnowledgeController {

    private final KnowledgeService knowledgeService;

    /**
     * 查看知识库当前状态(目录、已索引文件、分块数、失败列表等)
     */
    @GetMapping("/status")
    public Map<String, Object> status() {
        return Map.of(
                "code", 1,
                "message", "成功",
                "data", knowledgeService.getStatus()
        );
    }

    /**
     * 手动触发知识库重新扫描与索引重建
     */
    @PostMapping("/reload")
    public Map<String, Object> reload() {
        KnowledgeStatus status = knowledgeService.reload();
        return Map.of(
                "code", 1,
                "message", "知识库重载完成",
                "data", status
        );
    }

    /**
     * 调试检索接口: 预览问题命中的知识库片段与得分
     */
    @GetMapping("/search")
    public Map<String, Object> search(
            @RequestParam String q,
            @RequestParam(defaultValue = "4") int topK) {
        List<SearchHit> hits = knowledgeService.search(q, topK);
        return Map.of(
                "code", 1,
                "message", "成功",
                "data", hits
        );
    }

}
