package xyz.emqo.ocswebapi.controller;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import xyz.emqo.ocswebapi.dto.ApiResponse;

/**
 * 全局异常处理: 保证任何参数或解析错误都返回 OCS 可识别的 ApiResponse(code=0)
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ApiResponse handleMissingParam(MissingServletRequestParameterException e) {
        return ApiResponse.builder()
                .code(0)
                .message("缺少必填参数: " + e.getParameterName())
                .build();
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ApiResponse handleUnreadableBody(HttpMessageNotReadableException e) {
        return ApiResponse.builder()
                .code(0)
                .message("请求体格式错误, 请传入合法 JSON")
                .build();
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ApiResponse handleMethodNotSupported(HttpRequestMethodNotSupportedException e) {
        return ApiResponse.builder()
                .code(0)
                .message("不支持的请求方式: " + e.getMethod())
                .build();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ApiResponse handleIllegalArgument(IllegalArgumentException e) {
        return ApiResponse.builder()
                .code(0)
                .message(e.getMessage())
                .build();
    }

    @ExceptionHandler(Exception.class)
    public ApiResponse handleUnexpected(Exception e) {
        log.error("未处理的接口异常", e);
        return ApiResponse.builder()
                .code(0)
                .message("服务内部错误: " + e.getMessage())
                .build();
    }

}
