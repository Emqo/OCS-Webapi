/**
 * @Author: Emqo
 * @Date: 2026/11/09
 * @FileName: SearchRequest
 * @Description:
 */
package xyz.emqo.ocswebapi.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.util.List;

/**
 * 搜题请求(兼容 OCS 基础字段与图片/公式优化字段)
 */
@Data
public class SearchRequest {

    /**
     * 题目内容
     */
    private String title;

    /**
     * 题目类型: single(单选), multiple(多选), judgement(判断), completion(填空)
     * 兼容数字形式: 1-单选, 2-多选, 3-判断, 4-填空(其余归为其他)
     */
    private String type;

    /**
     * 题目选项，多个选项用\n分隔
     */
    private String options;

    /**
     * OCS 图片题优化: base64 data URL 数组, 顺序对应 [图片1]、[图片2]...
     */
    private List<String> images;

    /**
     * OCS 图片题优化: 题干中图片 URL 替换为 [图片N] 占位符后的文本
     */
    @JsonProperty("suggestion_title")
    private String suggestionTitle;

    /**
     * OCS 图片题优化: 选项中图片 URL 替换为 [图片N] 占位符后的文本
     */
    @JsonProperty("suggestion_options")
    private String suggestionOptions;

}
