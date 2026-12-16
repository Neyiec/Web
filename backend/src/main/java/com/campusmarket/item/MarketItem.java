package com.campusmarket.item;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * 商品详情视图，SellerView / ItemView 直接消费。
 * 由 MarketItemMapper 查询填充，走 MyBatis 的 setter 自动映射
 * （map-underscore-to-camel-case 已开启，seller_id → sellerId）。
 *
 * 注意：字段名即前端 JSON 字段名，改名等于改接口契约，需要同步前端。
 */
@Data
public class MarketItem {
    private long id;
    private long sellerId;
    private String title;
    private String description;
    private String category;
    private String campus;
    private String conditionCode;
    private String saleType;
    private BigDecimal price;
    private String status;
    private long version;
    private String reviewReason;
    private Long auctionId;
    private BigDecimal startPrice;
    private BigDecimal bidIncrement;
    private BigDecimal highestPrice;
    private Integer durationMinutes;
    private LocalDateTime endsAt;
    private boolean hasImage;
}
