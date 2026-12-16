package com.campusmarket.item;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * 集市列表项。字段名即前端 JSON 字段名，改名等于改接口契约。
 *
 * {@link #publishedAt} 是给游标分页用的（游标编码成 {@code publishedAt:id}），
 * 顺带也让前端能显示"发布于何时"。多返回一个字段属于向后兼容的加法。
 */
@Data
public class CatalogItem {
    private long id;
    private String title;
    private String category;
    private String campus;
    private String conditionCode;
    private String saleType;
    private BigDecimal displayPrice;
    private boolean hasBids;
    private boolean hasImage;
    private LocalDateTime publishedAt;
}
