package com.campusmarket.auction;

import java.math.BigDecimal;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 有人出价成功时发布的事件，用于把新价格即时推给所有"正在看这件商品"的人。
 *
 * <p>为什么是事件而不是在 {@code BidService} 里直接推 Socket：
 * <ul>
 *   <li>{@code bid()} 带 {@code @Transactional}。在方法体内推，事务可能随后回滚，
 *       观众会看到一个并不存在的价格。监听方用 {@code @TransactionalEventListener}
 *       （默认 phase = AFTER_COMMIT），只有提交成功才真正广播。</li>
 *   <li>推流是展示逻辑，出价是业务逻辑。让 {@code BidService} 只依赖一个事件类型，
 *       它就不用知道 WebSocket 的存在，也能脱离网络写单测。</li>
 * </ul>
 *
 * <p>字段刻意不含出价人身份：这个事件会扇出给所有围观者，
 * 带上 bidderId 等于把"谁在买这件东西"广播给全站。
 *
 * <p>由 {@code MarketSocket.auctionPriceChanged} 监听。
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class AuctionPriceChanged {
    private long itemId;
    private long auctionId;
    private BigDecimal highestPrice;
    private BigDecimal nextMinimum;
}
