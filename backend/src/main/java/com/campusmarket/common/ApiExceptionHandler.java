package com.campusmarket.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.server.ResponseStatusException;

/**
 * 把各类异常统一转换成 {@link Result}，同时保留原始 HTTP 状态码，
 * 让前端既能按状态码也可以按 code 判断结果。
 *
 * <p>Spring 在开启 {@code spring.mvc.problemdetails} 后会注册一个处理
 * {@link ResponseStatusException} 的 {@code ProblemDetailsExceptionHandler}。为避免它
 * 抢先输出 RFC 7807 结构，这里显式声明最高优先级。
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice
public class ApiExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Result<Void>> handleResponseStatus(ResponseStatusException error) {
        HttpStatusCode status = error.getStatusCode();
        String message = error.getReason() == null ? defaultMessage(status.value()) : error.getReason();
        return ResponseEntity.status(status).body(Result.fail(status.value(), message));
    }

    @ExceptionHandler({DataAccessException.class, CannotCreateTransactionException.class})
    ResponseEntity<Result<Void>> handleDatabaseError(Exception error) {
        log.warn("数据库访问失败", error);
        return failure(HttpStatus.SERVICE_UNAVAILABLE, "服务暂时不可用，请稍后重试。");
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<Result<Void>> handleUploadTooLarge(MaxUploadSizeExceededException error) {
        return failure(HttpStatus.PAYLOAD_TOO_LARGE, "上传的文件过大，请选择 5 MB 以内的图片。");
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class})
    ResponseEntity<Result<Void>> handleBadRequest(Exception error) {
        return failure(HttpStatus.BAD_REQUEST, "请求参数格式不正确。");
    }

    /**
     * 【优化-07 · 已落地】Bean Validation 的校验失败统一成 {@link Result}。
     *
     * <p>{@code @Valid} 抛出的异常里带着每条约束的 message，这里取第一条返回 ——
     * 前端只会展示一条错误提示，堆一串没有意义。字段名（{@code getField()}）不返回给用户，
     * 因为 message 已经是中文的，再拼上 "title: " 反而更难读。
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<Result<Void>> handleInvalidBody(MethodArgumentNotValidException error) {
        String message = error.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getDefaultMessage)
                .filter(text -> text != null && !text.isBlank())
                .findFirst()
                .orElse("请检查输入后重试。");
        return failure(HttpStatus.BAD_REQUEST, message);
    }

    @ExceptionHandler(RuntimeException.class)
    ResponseEntity<Result<Void>> handleUnexpected(RuntimeException error) {
        log.error("未处理的服务端异常", error);
        return failure(HttpStatus.INTERNAL_SERVER_ERROR, "服务器开小差了，请稍后重试。");
    }

    private ResponseEntity<Result<Void>> failure(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Result.fail(status.value(), message));
    }

    private String defaultMessage(int status) {
        return switch (status) {
            case 400 -> "请检查输入后重试。";
            case 401 -> "请先登录后再操作。";
            case 403 -> "当前账号没有权限。";
            case 404 -> "内容不存在或已变更。";
            case 413 -> "上传的文件过大。";
            case 503 -> "服务暂时不可用，请稍后重试。";
            default -> "操作失败，请稍后重试。";
        };
    }
}
