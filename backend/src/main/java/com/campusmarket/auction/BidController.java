package com.campusmarket.auction;

import java.math.BigDecimal;
import java.util.UUID;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import com.campusmarket.common.Result;
import com.campusmarket.security.MarketPrincipal;
import lombok.Data;

/**
 * 出价接口。
 *
 * 【优化-20 · 已落地】这里只剩参数绑定 + 结果包装，业务（幂等、行锁、最小加价、缓存失效）
 * 全部搬到了 {@link BidService}。判据还是那句：一个方法既有 @Transactional 又超过 15 行，
 * 它就该在 Service 里。好处是可以脱离 HTTP 写单测（不用起 MockMvc），
 * 也就不用为了测"重复 requestId"去拼一整个请求。
 *
 * 【优化-23 · 已落地】出价成功后由 Service 主动删掉行情缓存，不用再等 3 秒 TTL。
 */
@RestController
@RequestMapping("/api/auctions")
public class BidController {
    private final BidService service;

    public BidController(BidService service) {
        this.service = service;
    }

    @PostMapping("/{itemId}/bids")
    public Result<BidService.BidResult> bid(@AuthenticationPrincipal MarketPrincipal account,
                                            @PathVariable long itemId, @RequestBody BidInput input) {
        return Result.ok(service.bid(account.getId(), itemId, input.getAuctionId(), input.getRequestId(),
                input.getAmount()));
    }

    /** 出价请求体。 */
    @Data
    public static class BidInput {
        private long auctionId;
        private UUID requestId;
        private BigDecimal amount;
    }
}
