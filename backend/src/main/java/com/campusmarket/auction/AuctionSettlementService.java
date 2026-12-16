package com.campusmarket.auction;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.campusmarket.auction.AuctionSettledEvent.Outcome;
import com.campusmarket.item.ItemStatus;
import com.campusmarket.item.MarketItemMapper;

@Service
public class AuctionSettlementService {
    private static final Logger log = LoggerFactory.getLogger(AuctionSettlementService.class);

    private final AuctionSettlementMapper auctions;
    private final ApplicationEventPublisher events;
    private final MarketItemMapper items;

    public AuctionSettlementService(AuctionSettlementMapper auctions, ApplicationEventPublisher events,
                                    MarketItemMapper items) {
        this.auctions = auctions;
        this.events = events;
        this.items = items;
    }

    @Transactional
    public void settle(long auctionId) {
        /*
         * 【说明-26 · 加锁顺序，理解型，不建议乱改】
         *
         * 这三行的顺序看着别扭（先查 itemId，再锁 items，再锁 auctions），但它是必须的：
         * 全项目统一"先锁商品行、再锁拍卖/预约/会话行"。
         * 对照一下 BidService：items.lock(itemId) → bids.lockOpen(itemId)，顺序相同；
         * ReservationService.finish：items.lock → reservations.lock，顺序也相同。
         *
         * 如果这里图省事改成"先锁 auctions 再锁 items"，就会出现 A 事务持有拍卖等商品、
         * B 事务持有商品等拍卖 —— 典型的死锁，而且只在并发出价时偶发，本地测不出来。
         * 你自己加新的写操作时，务必沿用这个顺序。
         *
         * 另外记一句：这两次"探路查询"（itemId / lockDueAuction 返回 null 就 return）是幂等设计。
         * 定时任务是 fixedDelay 轮询的，同一场拍卖可能被重复捞到，靠"状态 + 行锁"保证只结算一次，
         * 而不是靠"任务只跑一次"。这是所有定时任务都该有的心态。
         */
        Long candidate = auctions.itemId(auctionId);
        if (candidate == null || items.lock(candidate) == null) {
            return;
        }
        Long itemId = auctions.lockDueAuction(auctionId);
        if (itemId == null) {
            return;
        }

        AuctionSettlementMapper.WinningBid winningBid = auctions.findWinningBid(auctionId);
        Outcome outcome = winningBid == null ? Outcome.UNSOLD : Outcome.SETTLED;
        String itemStatus = winningBid == null ? ItemStatus.UNSOLD.db() : ItemStatus.RESERVED.db();
        if (auctions.finishItem(itemId, itemStatus) != 1) {
            /*
             * 【BUG-27 · 已修复】这不是"服务器坏了"，是"状态被别人改了"。
             *
             * 原来的写法抛 IllegalStateException → ApiExceptionHandler 兜成 500；
             * 而定时任务是 catch RuntimeException 打日志继续，这场拍卖仍是 OPEN，
             * 下一轮轮询又捞到它 —— 于是每秒刷一条 ERROR，日志被刷爆却没有任何进展。
             *
             * 修法：和上面两个 null 判断保持同一语义（"没得结算了"）→ return，
             * 用 log.info 留一行痕就够了。级别用 info 不是 error：预期内的竞争不是故障。
             *
             * 还没做的部分（需要改表，单独排期）：auctions 加 retry_count，
             * 连续 N 次结算失败就标记成人工处理，避免真出现数据不一致时无限重试。
             * 现在能兜住是因为 finishItem 的 WHERE 带了 status='AUCTIONING'，
             * 状态一旦被别人改掉，这条拍卖就再也进不来，不会真的无限刷。
             */
            log.info("拍卖 {} 的商品 {} 状态已变更，跳过本次结算", auctionId, itemId);
            return;
        }

        Long reservationId = null;
        if (winningBid != null) {
            /*
             * 【优化-02 · 同类问题已一并修掉】不再"插完再查一次 id"。
             * 用 @Options(useGeneratedKeys) 回填，省掉一次往返，也不再依赖同连接。
             */
            AuctionSettlementMapper.NewReservation created = new AuctionSettlementMapper.NewReservation(
                    null, itemId, auctionId, winningBid.getBidderId(), winningBid.getAmount());
            auctions.createReservation(created);
            reservationId = created.getId();
        }
        auctions.finishAuction(auctionId, outcome.name(), winningBid == null ? null : winningBid.getAmount());
        events.publishEvent(new AuctionSettledEvent(auctionId, itemId, reservationId, outcome));
    }
}
