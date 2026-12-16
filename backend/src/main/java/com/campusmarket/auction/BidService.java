package com.campusmarket.auction;

import java.math.BigDecimal;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.campusmarket.item.ItemLimits;
import com.campusmarket.item.ItemStatus;
import com.campusmarket.item.MarketItemMapper;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import static com.campusmarket.item.MarketItemService.requireState;

/**
 * 出价（【优化-20 · 已落地】：从 {@code BidController} 搬出来的业务逻辑）。
 *
 * <p>搬家时顺带做掉的两件事：
 * <ol>
 *   <li>最小有效价只在 Java 里算一次，SQL 里那份（{@code COALESCE(highest_price+bid_increment, start_price)}）
 *       保留给"只读行情"用 —— 它不需要和出价逻辑保持同步，因为它算的是"下一次最少出多少"，
 *       而这里算的是"这次出价够不够"。两处公式仍然一致，但边界不同：一个用于展示，一个用于判定。</li>
 *   <li>出价成功后主动删行情缓存，出价的人不用再盯着旧价格 3 秒（见 {@link QuoteCache}）。</li>
 * </ol>
 *
 * <p>加锁顺序仍然是"先锁商品行，再锁拍卖行"（说明-10 / 说明-26）。
 */
@Service
public class BidService {
    private final MarketItemMapper items;
    private final BidMapper bids;
    private final ItemLimits limits;
    private final QuoteCache quotes;
    private final ApplicationEventPublisher events;

    public BidService(MarketItemMapper items, BidMapper bids, ItemLimits limits, QuoteCache quotes,
                      ApplicationEventPublisher events) {
        this.items = items;
        this.bids = bids;
        this.limits = limits;
        this.quotes = quotes;
        this.events = events;
    }

    @Transactional
    public BidResult bid(long bidder, long itemId, long auctionId, UUID requestId, BigDecimal amount) {
        if (!limits.validPrice(amount) || requestId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请填写有效的出价金额。");
        }
        MarketItemMapper.LockedItem item = items.lock(itemId);
        requireState(item != null && ItemStatus.AUCTIONING.matches(item.getStatus())
                && item.getSellerId() != bidder, "当前商品无法竞拍。");
        BidMapper.OpenAuction auction = bids.lockOpen(itemId);
        requireState(auction != null && auction.getId() == auctionId, "本场拍卖已结束，请刷新。");

        String request = requestId.toString();
        BigDecimal prior = bids.existing(auction.getId(), bidder, request);
        if (prior != null) {
            requireState(prior.compareTo(amount) == 0, "该请求编号已用于其他出价金额。");
            return new BidResult(auction.getHighestPrice());
        }
        requireState(auction.isAccepting(), "本场拍卖已结束。");
        BigDecimal minimum = auction.getHighestPrice() == null ? auction.getStartPrice()
                : auction.getHighestPrice().add(auction.getBidIncrement());
        requireState(amount.compareTo(minimum) >= 0, "当前最低有效出价为 " + minimum.toPlainString() + " 元。");

        bids.insert(auction.getId(), bidder, request, amount);
        bids.updatePrice(auction.getId(), amount);
        quotes.evict(itemId);
        /*
         * 广播给所有正在看这件商品的人（【需求-29 · 实时行情】）。
         *
         * nextMinimum 直接用刚算出来的 minimum，不再查一次库 —— 它和本次判定用的是同一个值，
         * 不会出现"推出去的最低价"和"校验用的最低价"不一致。
         *
         * 注意这里是"发布事件"而不是"调 Socket 推送"：监听方 MarketSocket.auctionPriceChanged
         * 带 @TransactionalEventListener，默认 AFTER_COMMIT，所以只有事务提交成功才真正发出去。
         * 反之如果在这里直接 socket.push，一旦后面回滚，观众会看到一个并不存在的价格。
         *
         * 幂等分支（上面的 prior != null）不走到这里 —— 重复请求没有改变价格，不该再广播一次。
         */
        events.publishEvent(new AuctionPriceChanged(itemId, auction.getId(), amount, minimum));
        return new BidResult(amount);
    }

    /**
     * 出价结果。
     *
     * <p>以前返回 {@code Map<String, BigDecimal>}：key 拼错编译器不报错，
     * 也没法在文档里约束字段。换成小对象后 JSON 结构完全一样（{@code {"highestPrice": 120}}），
     * 前端不用改。
     */
    @Data
    @AllArgsConstructor
    @NoArgsConstructor
    public static class BidResult {
        private BigDecimal highestPrice;
    }
}
