package com.campusmarket.item;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 集市检索条件，作为 Mapper 的单个入参使用（SQL 里用 #{keyword} 等取值）。
 * 包内可见：只允许 item 包内的 Controller / Mapper 构造。
 *
 * 【优化-25】新增 {@link #cursorAt} / {@link #cursorId} 两个字段用于游标分页：
 * 有游标时 SQL 用 {@code (published_at,id) < (?,?)}，{@link #offset} 不再参与；
 * 没游标时退回 LIMIT/OFFSET。两种模式共用一个对象，SQL 里各一个 &lt;if&gt; 分支。
 *
 * 因为字段变多了（10 个位置参数太容易错位），改成"无参构造 + setter"装配，
 * 所以这里保留一个包内可见的无参构造器。
 */
@Data
@AllArgsConstructor(access = AccessLevel.PACKAGE)
@NoArgsConstructor(access = AccessLevel.PACKAGE)
class CatalogFilter {
    private String keyword;
    private String category;
    private String saleType;
    private BigDecimal minPrice;
    private BigDecimal maxPrice;
    private String sort;
    private long offset;
    private int limit;
    private LocalDateTime cursorAt;
    private Long cursorId;
}
