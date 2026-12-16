package com.campusmarket.item;

import com.fasterxml.jackson.annotation.JsonProperty;

import jakarta.validation.constraints.NotBlank;

import java.math.BigDecimal;
import lombok.Data;

/**
 * 发布 / 修改商品的请求体。由 Jackson 从 JSON 反序列化，必须有公共无参构造器。
 *
 * 注意：这里没有 id / status 等字段 —— 那些只能由服务端决定，
 * 客户端传了也不会生效（Jackson 默认忽略未知字段时才不报错，见 spring.jackson 配置）。
 * {@link #id} 不是客户端传的，是 insert 时 MyBatis 回填自增主键用的（@Options keyProperty="input.id"）。
 */
@Data
public class ItemSubmission {
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private Long id;

    /*
     * 【优化-07 · 已落地】"字段自身是否为空"用声明式注解，Controller 上加 @Valid 触发。
     * 校验失败由 ApiExceptionHandler 的 MethodArgumentNotValidException 分支转成
     * Result.fail(400, 第一条 message)，前端拿到的仍然是统一的 {code,message,data}。
     *
     * 这里**故意只写 @NotBlank 不写 @Size**：长度上限来自 app.item.title-max（可配置），
     * 而注解的 max 必须是编译期常量。想让长度也声明式，就得放弃可配置 —— 二选一，
     * 项目选可配置，长度校验留在 MarketItemService.validate()。
     */
    @NotBlank(message = "请输入商品标题。")
    private String title;

    @NotBlank(message = "请输入商品描述。")
    private String description;

    private String category;

    @NotBlank(message = "请选择校区。")
    private String campus;

    private String conditionCode;
    private String saleType;
    private BigDecimal price;
    private BigDecimal startPrice;
    private BigDecimal bidIncrement;
    private Integer durationMinutes;
}
