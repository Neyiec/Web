package com.campusmarket.item;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * {@code items.status} 的全部取值。
 *
 * <p>数据库列仍然是 {@code VARCHAR(16)}（不改列类型，避免引入 MyBatis TypeHandler 的迁移风险），
 * 枚举只负责 Java 侧的"拼写安全"：调用方写 {@code ItemStatus.ON_SALE.matches(status)}，
 * 而不是 {@code "ON_SALE".equals(status)} —— 拼错一个字母会变成编译错误，
 * 而不是运行时"状态机莫名卡住"。
 *
 * <p>取值必须与 {@code sql/01_create_schema.sql} 里 {@code ck_items_status} 的 CHECK 约束一一对应，
 * 两边任何一侧新增状态都要同步。
 */
public enum ItemStatus {
    DRAFT,
    PENDING_REVIEW,
    REJECTED,
    ON_SALE,
    AUCTIONING,
    RESERVED,
    SOLD,
    OFF_SHELF,
    UNSOLD,
    BLOCKED,
    DELETED;

    /** 入库用的字符串，等于 {@link #name()}，显式写出来是为了让调用点一眼看出这是"要落库的值"。 */
    public String db() {
        return name();
    }

    /** 判断某个数据库读出来的字符串是不是当前状态。null 安全。 */
    public boolean matches(String value) {
        return name().equals(value);
    }

    /** 字符串转枚举，无法识别时返回 null（宁可返回 null 让调用方显式判断，也不抛异常）。 */
    public static ItemStatus of(String value) {
        return Arrays.stream(values()).filter(status -> status.name().equals(value)).findFirst().orElse(null);
    }

    /** 把若干状态转成字符串集合，用于 {@code Set.of(状态...)} 那种场合，避免手写字符串。 */
    public static Set<String> names(ItemStatus... statuses) {
        return Arrays.stream(statuses).map(ItemStatus::db).collect(Collectors.toUnmodifiableSet());
    }
}
