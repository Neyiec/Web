package com.campusmarket.auction;

import java.math.BigDecimal;
import java.util.List;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Mapper
public interface AuctionSettlementMapper {
    @Select("""
            SELECT a.id
            FROM auctions a
            JOIN items i ON i.id = a.item_id AND i.status = 'AUCTIONING'
            WHERE a.status = 'OPEN' AND a.ends_at <= UTC_TIMESTAMP(3)
            ORDER BY a.ends_at, a.id
            LIMIT 50
            """)
    List<Long> findDueAuctionIds();

    @Select("SELECT item_id FROM auctions WHERE id=#{auctionId}")
    Long itemId(long auctionId);

    @Select("""
            SELECT item_id
            FROM auctions
            WHERE id = #{auctionId} AND status = 'OPEN' AND ends_at <= UTC_TIMESTAMP(3)
            FOR UPDATE
            """)
    Long lockDueAuction(@Param("auctionId") long auctionId);

    @Select("""
            SELECT bidder_id, amount
            FROM auction_bids
            WHERE auction_id = #{auctionId}
            ORDER BY amount DESC, id
            LIMIT 1
            FOR UPDATE
            """)
    WinningBid findWinningBid(@Param("auctionId") long auctionId);

    @Update("""
            UPDATE items
            SET status = #{status}
            WHERE id = #{itemId} AND sale_type = 'AUCTION' AND status = 'AUCTIONING'
            """)
    int finishItem(@Param("itemId") long itemId, @Param("status") String status);

    @Update("""
            UPDATE auctions
            SET status = #{status}, highest_price = #{highestPrice,jdbcType=DECIMAL},
                settled_at = UTC_TIMESTAMP(3), version = version + 1
            WHERE id = #{auctionId}
            """)
    void finishAuction(@Param("auctionId") long auctionId, @Param("status") String status,
                       @Param("highestPrice") BigDecimal highestPrice);

    @Options(useGeneratedKeys = true, keyColumn = "id", keyProperty = "id")
    @Insert("""
            INSERT INTO reservations (item_id, buyer_id, auction_id, agreed_price)
            VALUES (#{itemId}, #{bidderId}, #{auctionId}, #{amount})
            """)
    void createReservation(NewReservation reservation);

    @Select("""
            SELECT i.seller_id,r.buyer_id FROM auctions a
            JOIN items i ON i.id=a.item_id
            LEFT JOIN reservations r ON r.auction_id=a.id
            WHERE a.id=#{auctionId}
            """)
    Recipients recipients(long auctionId);

    /** 中标出价。查询结果对象，走 setter 自动映射。 */
    @Data
    static class WinningBid {
        private long bidderId;
        private BigDecimal amount;
    }

    /** 结算通知的接收方：卖家必有，买家在流拍时为 null。 */
    @Data
    static class Recipients {
        private long sellerId;
        private Long buyerId;
    }

    /**
     * 待插入的预约。用对象而不是 4 个 @Param 的唯一原因：
     * 自增主键要回填到 {@link #id}（{@code @Options(keyProperty = "id")}），
     * 这样结算时就不用"插完再 SELECT 一次 id"。
     */
    @Data
    @AllArgsConstructor
    @NoArgsConstructor
    static class NewReservation {
        private Long id;
        private long itemId;
        private long auctionId;
        private long bidderId;
        private BigDecimal amount;
    }
}
