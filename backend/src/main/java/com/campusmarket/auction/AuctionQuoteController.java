package com.campusmarket.auction;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import com.campusmarket.common.Result;
import lombok.Data;
import lombok.AllArgsConstructor;
import lombok.NoArgsConstructor;

/**
 * 拍卖行情（只读展示）。
 *
 * 【优化-23 · 已落地】缓存读写全部走 {@link QuoteCache}：
 * key 只有一处拼法、出价成功后会主动失效，出价的人不用再等 3 秒才看到自己的价格。
 */
@RestController
public class AuctionQuoteController {
    private final BidMapper bids;
    private final QuoteCache quotes;

    public AuctionQuoteController(BidMapper bids, QuoteCache quotes) {
        this.bids = bids;
        this.quotes = quotes;
    }

    @GetMapping("/api/items/{id}/quote")
    public Result<Quote> quote(@PathVariable long id) {
        Quote cached = quotes.find(id);
        if (cached != null) {
            return Result.ok(cached);
        }
        Quote current = bids.publicQuote(id);
        if (current == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "当前拍卖已结束。");
        }
        quotes.put(id, current);
        return Result.ok(current);
    }

    /** 拍卖行情，同时用于 Redis 缓存读写。 */
    @Data
    @AllArgsConstructor
    @NoArgsConstructor
    public static class Quote {
        private long auctionId;
        private BigDecimal highestPrice;
        private BigDecimal nextMinimum;
        private LocalDateTime endsAt;
    }
}
