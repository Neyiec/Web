package com.campusmarket.item;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.campusmarket.common.Result;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;

@RestController
public class CatalogController {
    private static final Set<String> SALE_TYPES = Set.of("", "FIXED_PRICE", "AUCTION");
    private static final Set<String> SORTS = Set.of("recent", "price-asc", "price-desc");
    private static final int DEFAULT_PAGE_SIZE = 12;
    private static final int MAX_PAGE_SIZE = 48;

    private final CatalogMapper catalogMapper;
    private final ItemLimits limits;

    public CatalogController(CatalogMapper catalogMapper, ItemLimits limits) {
        this.catalogMapper = catalogMapper;
        this.limits = limits;
    }

    /*
     * 【优化-24 · 已落地】list() 不再自己写一套，"带默认参数的 search"。
     *
     * 以前 list 固定 24 条、不校验 category、不支持分页，结果 /api/items 传错分类名返回空列表，
     * 而 /api/items/search 返回 400 —— 首页出 bug 搜索页不出，排查时非常费劲。
     * 现在两个入口共用同一个 query()，校验和 SQL 只有一份。
     *
     * 返回类型保持"数组"不变，是为了不破坏已发布的接口契约（API.md 第 9 节）；
     * 需要分页信息请走 /api/items/search。
     */
    @GetMapping("/api/items")
    public Result<List<CatalogItem>> list(@RequestParam(defaultValue = "") String keyword,
                                          @RequestParam(defaultValue = "") String category) {
        return Result.ok(query(keyword, category, "", null, null, "recent", 1, 24, null).getItems());
    }

    @GetMapping("/api/items/search")
    public Result<CatalogPage> search(@RequestParam(defaultValue = "") String keyword,
                                      @RequestParam(defaultValue = "") String category,
                                      @RequestParam(defaultValue = "") String saleType,
                                      @RequestParam(required = false) BigDecimal minPrice,
                                      @RequestParam(required = false) BigDecimal maxPrice,
                                      @RequestParam(defaultValue = "recent") String sort,
                                      @RequestParam(defaultValue = "1") int page,
                                      @RequestParam(defaultValue = "12") int pageSize,
                                      @RequestParam(required = false) String cursor) {
        return Result.ok(query(keyword, category, saleType, minPrice, maxPrice, sort, page, pageSize, cursor));
    }

    /**
     * 【优化-25 · 已落地】OFFSET 分页 + 游标分页双模式。
     *
     * <p>OFFSET 的两个老毛病：深翻页要扫过前 offset 行；翻页时有人新发商品会"跳条"
     * （第 2 页的基准变了）。游标分页（keyset）把这两个问题一起解决：
     * 传上一页最后一条的游标，SQL 变成 {@code WHERE (published_at,id) < (?,?)}，
     * 走的是 {@code ix_items_market} 索引，翻到第 500 页和第 1 页一样快。
     *
     * <p>限制：游标只在 {@code sort=recent} 下成立。价格排序的基准是会变的（有人出价就变），
     * 用游标会漏数据，所以这里直接 400，而不是给你一个"看起来能用其实会丢条"的结果。
     *
     * <p>两种模式并存是为了平滑迁移：老前端继续传 page，新前端传 cursor。
     */
    private CatalogPage query(String keyword, String category, String saleType, BigDecimal minPrice,
                              BigDecimal maxPrice, String sort, int page, int pageSize, String cursor) {
        String search = keyword.strip();
        if (search.codePointCount(0, search.length()) > 100 || !SALE_TYPES.contains(saleType)
                || (!category.isEmpty() && !MarketItemService.CATEGORIES.contains(category))
                || !SORTS.contains(sort) || page < 1 || pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请检查商品筛选或分页参数。");
        }
        if (!validBound(minPrice) || !validBound(maxPrice)
                || (minPrice != null && maxPrice != null && minPrice.compareTo(maxPrice) > 0)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请填写有效的价格区间，最低价不能高于最高价。");
        }
        CursorKeys keys = cursor == null || cursor.isBlank() ? null : CursorKeys.decode(cursor);
        if (keys != null && !"recent".equals(sort)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "游标翻页只支持按最新发布排序。");
        }

        /*
         * 多取一条用来判断 hasNext，比再发一条 COUNT(*) 便宜：
         * 拿到 13 条说明还有下一页，返回前 12 条即可。
         */
        CatalogFilter filter = new CatalogFilter();
        filter.setKeyword(search);
        filter.setCategory(category);
        filter.setSaleType(saleType);
        filter.setMinPrice(minPrice);
        filter.setMaxPrice(maxPrice);
        filter.setSort(sort);
        filter.setLimit(pageSize + 1);
        if (keys == null) {
            filter.setOffset((long) (page - 1) * pageSize);
        }
        if (keys != null) {
            filter.setCursorAt(keys.publishedAt());
            filter.setCursorId(keys.id());
        }

        List<CatalogItem> items = catalogMapper.findPublicItems(filter);
        boolean hasNext = items.size() > pageSize;
        List<CatalogItem> pageItems = hasNext ? items.subList(0, pageSize) : items;
        String nextCursor = null;
        if (hasNext && !pageItems.isEmpty()) {
            CatalogItem last = pageItems.get(pageItems.size() - 1);
            nextCursor = CursorKeys.encode(last.getPublishedAt(), last.getId());
        }
        return new CatalogPage(pageItems, page, hasNext, nextCursor);
    }

    private boolean validBound(BigDecimal value) {
        return value == null || value.scale() <= 2 && (value.signum() == 0 || limits.validPrice(value));
    }

    /**
     * 游标：{@code base64url(publishedAt的毫秒时间戳:id)}。
     *
     * <p>为什么不直接传 id：排序键是 {@code (published_at, id)}，单传 id 无法表达
     * "发布时间早于这一条"这个条件，会出现"商品被重新上架后，游标跳条"的问题。
     * 编码成 base64 只是为了避免前端拼字符串（也顺手把内部排序细节挡住，将来换排序字段不用改前端）。
     */
    private record CursorKeys(LocalDateTime publishedAt, long id) {
        static String encode(LocalDateTime publishedAt, long id) {
            long millis = publishedAt.toInstant(ZoneOffset.UTC).toEpochMilli();
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString((millis + ":" + id).getBytes(StandardCharsets.UTF_8));
        }

        static CursorKeys decode(String cursor) {
            try {
                String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
                String[] parts = raw.split(":");
                return new CursorKeys(
                        LocalDateTime.ofInstant(Instant.ofEpochMilli(Long.parseLong(parts[0])), ZoneOffset.UTC),
                        Long.parseLong(parts[1]));
            } catch (RuntimeException invalid) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "分页游标无效，请重新筛选。");
            }
        }
    }

    /** 分页结果。nextCursor 为空表示没有下一页。 */
    @Data
    @AllArgsConstructor
    @NoArgsConstructor
    public static class CatalogPage {
        private List<CatalogItem> items;
        private int page;
        private boolean hasNext;
        private String nextCursor;
    }
}
