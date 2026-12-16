package com.campusmarket.auction;

import lombok.Data;
import lombok.AllArgsConstructor;
import lombok.NoArgsConstructor;

/**
 * 拍卖结算完成后对外广播的事件体，Kafka 的 value 就是它的 JSON。
 *
 * 注意：必须保留公共无参构造器和 setter —— Jackson 反序列化（消费者 / 重放消息）依赖它们，
 * 只留全参构造器会在消费端抛 InvalidDefinitionException。
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class AuctionSettledEvent {
    private long auctionId;
    private long itemId;
    private Long reservationId;
    private Outcome outcome;

    public enum Outcome {
        SETTLED, UNSOLD
    }
}
