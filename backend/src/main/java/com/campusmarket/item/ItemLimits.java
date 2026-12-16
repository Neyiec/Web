package com.campusmarket.item;

import java.math.BigDecimal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import lombok.Data;

/**
 * 商品相关的业务阈值，全部来自 {@code app.item.*}（见 application.yml）。
 *
 * <p>【优化-06 · 已落地】原来 100 / 4000 / 64 / 10080 / 99999999.99 这些数字写死在
 * {@link MarketItemService} 里，课程要求一改就要翻代码再重新编译。现在统一读配置，
 * 答辩时可以当"业务参数可配置"讲，也便于给不同环境配不同上限。
 *
 * <p>唯一**不能**配置的是密码的 72 字节上限 —— 那是 BCrypt 的硬约束（超长会被静默截断），
 * 属于算法限制而不是业务参数，所以留在 {@code RegistrationService} 里并加了注释。
 */
@Component
@ConfigurationProperties(prefix = "app.item")
@Data
public class ItemLimits {
    /** 标题最大字数。 */
    private int titleMax = 100;
    /** 描述最大字数。 */
    private int descriptionMax = 4000;
    /** 校区字段最大字数（改成枚举校验后主要用于兜底）。 */
    private int campusMax = 64;
    /** 拍卖时长上限（分钟），默认 7 天。 */
    private int durationMinutesMax = 10080;
    /** 驳回原因最大字数。 */
    private int reasonMax = 500;
    /** 价格上限，也就是 DECIMAL(10,2) 能放下的最大值。 */
    private BigDecimal maxPrice = new BigDecimal("99999999.99");

    /**
     * 价格是否合法：非空、大于 0、最多两位小数、不超过上限。
     *
     * <p>以前是 {@code MarketItemService} 上的静态方法，和写死的 MAX_PRICE 绑在一起。
     * 上限一旦可配置，静态方法就没法读了，所以挪到这个 Bean 上 ——
     * 调用方（BidController / CatalogController）注入即可。
     */
    public boolean validPrice(BigDecimal price) {
        return price != null && price.signum() > 0 && price.scale() <= 2 && price.compareTo(maxPrice) <= 0;
    }
}
