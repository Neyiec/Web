package com.campusmarket.reservation;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import org.apache.ibatis.annotations.*;
import lombok.Data;

@Mapper
public interface ReservationMapper {
    String VIEW = """
            SELECT r.id,r.item_id,i.title,i.seller_id,r.buyer_id,r.auction_id,r.agreed_price,
                   r.status,r.buyer_confirmed_at,r.seller_confirmed_at
            FROM reservations r JOIN items i ON i.id=r.item_id
            """;

    @Select(VIEW + "WHERE i.seller_id=#{account} OR r.buyer_id=#{account} ORDER BY r.id DESC")
    List<Reservation> list(long account);

    @Select("SELECT item_id FROM reservations WHERE id=#{id}")
    Long itemId(long id);

    /**
     * 找出超时未完成的预约（【需求-08】）。
     *
     * <p>只取 id，真正的状态判断和状态流转都走 {@link ReservationService#expire(long)}，
     * 不在 SQL 里直接 UPDATE —— 否则"取消预约要顺带改商品状态"这条规则就有了两份实现。
     * LIMIT 是为了让一轮任务不会长时间占着锁：剩下的下一轮继续。
     */
    @Select("""
            SELECT id FROM reservations
            WHERE status='ACTIVE' AND created_at < UTC_TIMESTAMP(3) - INTERVAL #{minutes} MINUTE
            ORDER BY id
            LIMIT #{limit}
            """)
    List<Long> findExpiredActiveIds(@Param("minutes") long minutes, @Param("limit") int limit);

    @Select(VIEW + "WHERE r.id=#{id} FOR UPDATE")
    Reservation lock(long id);

    @Select("""
            SELECT id,item_id FROM reservations
            WHERE buyer_id=#{buyer} AND client_request_id=#{requestId}
            """)
    RequestMatch existing(@Param("buyer") long buyer, @Param("requestId") String requestId);

    @Insert("""
            INSERT INTO reservations(item_id,buyer_id,client_request_id,agreed_price)
            VALUES(#{item},#{buyer},#{requestId},#{price})
            ON DUPLICATE KEY UPDATE id=id
            """)
    void reserve(@Param("item") long item, @Param("buyer") long buyer,
                 @Param("requestId") String requestId, @Param("price") BigDecimal price);

    @Update("""
            UPDATE reservations SET
                buyer_confirmed_at=IF(#{buyer},COALESCE(buyer_confirmed_at,UTC_TIMESTAMP(3)),buyer_confirmed_at),
                seller_confirmed_at=IF(#{buyer},seller_confirmed_at,COALESCE(seller_confirmed_at,UTC_TIMESTAMP(3))),
                status=#{status}
            WHERE id=#{id}
            """)
    void confirm(@Param("id") long id, @Param("buyer") boolean buyer, @Param("status") String status);

    @Update("UPDATE reservations SET status='CANCELLED' WHERE id=#{id}")
    void cancel(long id);

    /** 幂等判断用：同一个 client_request_id 命中时只取 id 和商品 id。 */
    @Data
    static class RequestMatch {
        private long id;
        private long itemId;
    }

    /** 预约视图，字段名即前端 JSON 字段名。 */
    @Data
    static class Reservation {
        private long id;
        private long itemId;
        private String title;
        private long sellerId;
        private long buyerId;
        private Long auctionId;
        private BigDecimal agreedPrice;
        private String status;
        private LocalDateTime buyerConfirmedAt;
        private LocalDateTime sellerConfirmedAt;
    }
}
