package com.campusmarket.common;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.http.HttpServletResponse;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.http.MediaType;

/**
 * 在过滤器链中直接写出统一响应体。Spring Security 的认证、授权和 CSRF 失败发生在进入
 * 控制器之前，无法由 {@link ApiExceptionHandler} 处理，需要在这里补上同样的 JSON 结构。
 */
public final class JsonErrors {
    private JsonErrors() {
    }

    public static void write(ObjectMapper json, HttpServletResponse response, int status, String message)
            throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        json.writeValue(response.getOutputStream(), Result.fail(status, message));
    }
}
