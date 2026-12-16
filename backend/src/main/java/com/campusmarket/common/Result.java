package com.campusmarket.common;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 统一响应体。所有 JSON 接口都返回该结构，图片下载等二进制接口除外。
 *
 * <ul>
 *   <li>{@code code} 与 HTTP 状态码保持一致：2xx 表示业务成功，4xx/5xx 表示失败原因。</li>
 *   <li>{@code message} 是可直接展示给用户的中文提示，前端无需再维护错误码文案。</li>
 *   <li>{@code data} 承载业务数据，无返回值时为 {@code null}，字段始终存在。</li>
 * </ul>
 *
 * @param <T> 业务数据类型
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
@JsonPropertyOrder({"code", "message", "data"})
@Data
@AllArgsConstructor
@NoArgsConstructor
public class Result<T> {
    private static final int OK = 200;
    private static final int CREATED = 201;

    private int code;
    private String message;
    private T data;

    public static <T> Result<T> ok(T data) {
        return new Result<>(OK, "成功", data);
    }

    public static Result<Void> ok() {
        return new Result<>(OK, "成功", null);
    }

    public static <T> Result<T> created(T data) {
        return new Result<>(CREATED, "创建成功", data);
    }

    public static Result<Void> created() {
        return new Result<>(CREATED, "创建成功", null);
    }

    public static <T> Result<T> fail(int code, String message) {
        return new Result<>(code, message, null);
    }
}
