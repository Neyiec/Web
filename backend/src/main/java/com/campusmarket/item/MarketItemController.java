package com.campusmarket.item;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import com.campusmarket.common.Result;
import com.campusmarket.security.MarketPrincipal;
import jakarta.validation.Valid;
import lombok.Data;

@RestController
@RequestMapping("/api")
public class MarketItemController {
    private final MarketItemMapper items;
    private final MarketItemService market;

    public MarketItemController(MarketItemMapper items, MarketItemService market) {
        this.items = items;
        this.market = market;
    }

    @GetMapping("/items/{id}")
    public Result<MarketItem> details(@PathVariable long id) {
        return Result.ok(market.publicItem(id));
    }

    @GetMapping("/seller/items")
    public Result<List<MarketItem>> mine(@AuthenticationPrincipal MarketPrincipal account,
                                         @RequestParam(defaultValue = "1") int page,
                                         @RequestParam(defaultValue = "20") int pageSize) {
        return Result.ok(items.sellerItems(account.getId(), pageSize(pageSize), offset(page, pageSize)));
    }

    @PostMapping("/seller/items")
    @ResponseStatus(HttpStatus.CREATED)
    public Result<Map<String, Long>> create(@AuthenticationPrincipal MarketPrincipal account,
                                            @Valid @RequestBody ItemSubmission input) {
        return Result.created(Map.of("id", market.create(account.getId(), input)));
    }

    @PutMapping("/seller/items/{id}")
    public Result<Void> revise(@AuthenticationPrincipal MarketPrincipal account, @PathVariable long id,
                               @Valid @RequestBody ItemSubmission input) {
        market.revise(account.getId(), id, input);
        return Result.ok();
    }

    @PostMapping("/seller/items/{id}/submit")
    public Result<Void> submit(@AuthenticationPrincipal MarketPrincipal account, @PathVariable long id) {
        market.submit(account.getId(), id);
        return Result.ok();
    }

    @PostMapping("/seller/items/{id}/withdraw")
    public Result<Void> withdraw(@AuthenticationPrincipal MarketPrincipal account, @PathVariable long id) {
        market.withdraw(account.getId(), id);
        return Result.ok();
    }

    @DeleteMapping("/seller/items/{id}")
    public Result<Void> delete(@AuthenticationPrincipal MarketPrincipal account, @PathVariable long id) {
        market.deleteDraft(account.getId(), id);
        return Result.ok();
    }

    @GetMapping("/admin/reviews")
    public Result<List<MarketItem>> pending(@RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "20") int pageSize) {
        return Result.ok(items.pendingItems(pageSize(pageSize), offset(page, pageSize)));
    }

    @PostMapping("/admin/reviews/{id}")
    public Result<Void> review(@AuthenticationPrincipal MarketPrincipal account, @PathVariable long id,
                               @RequestBody ReviewInput review) {
        market.review(account.getId(), id, review.getVersion(), review.isApproved(), review.getReason());
        return Result.ok();
    }

    /** 审核请求体。 */
    @Data
    public static class ReviewInput {
        private long version;
        private boolean approved;
        private String reason;
    }

    /** 页大小收敛到 1..100，避免有人传 pageSize=100000 把库拖死。 */
    private static int pageSize(int requested) {
        return Math.min(Math.max(requested, 1), 100);
    }

    /** page 从 1 开始；算出 SQL 的 OFFSET，非法 page 归一到第 1 页。 */
    private static long offset(int page, int pageSize) {
        return (long) (Math.max(page, 1) - 1) * pageSize(pageSize);
    }
}
