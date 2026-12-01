package com.campusmarket.item;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class CatalogController {
    private static final Set<String> SALE_TYPES = Set.of("", "FIXED_PRICE", "AUCTION");
    private static final Set<String> SORTS = Set.of("recent", "price-asc", "price-desc");
    private final CatalogMapper catalogMapper;

    public CatalogController(CatalogMapper catalogMapper) {
        this.catalogMapper = catalogMapper;
    }

    @GetMapping("/api/items")
    public List<CatalogItem> list(@RequestParam(defaultValue = "") String keyword,
                                  @RequestParam(defaultValue = "") String category) {
        return catalogMapper.findPublicItems(new CatalogFilter(keyword.strip(), category, "", null, null,
                "recent", 0, 24));
    }

    @GetMapping("/api/items/search")
    public CatalogPage search(@RequestParam(defaultValue = "") String keyword,
                              @RequestParam(defaultValue = "") String category,
                              @RequestParam(defaultValue = "") String saleType,
                              @RequestParam(required = false) BigDecimal minPrice,
                              @RequestParam(required = false) BigDecimal maxPrice,
                              @RequestParam(defaultValue = "recent") String sort,
                              @RequestParam(defaultValue = "1") int page,
                              @RequestParam(defaultValue = "12") int pageSize) {
        String search = keyword.strip();
        if (search.codePointCount(0, search.length()) > 100 || !SALE_TYPES.contains(saleType)
                || (!category.isEmpty() && !MarketItemService.CATEGORIES.contains(category))
                || !SORTS.contains(sort) || page < 1 || pageSize < 1 || pageSize > 48) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请检查商品筛选或分页参数。");
        }
        if (!validBound(minPrice) || !validBound(maxPrice)
                || (minPrice != null && maxPrice != null && minPrice.compareTo(maxPrice) > 0)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请填写有效的价格区间，最低价不能高于最高价。");
        }
        long offset = (long) (page - 1) * pageSize;
        var items = catalogMapper.findPublicItems(new CatalogFilter(search, category, saleType, minPrice, maxPrice,
                sort, offset, pageSize + 1));
        boolean hasNext = items.size() > pageSize;
        return new CatalogPage(hasNext ? items.subList(0, pageSize) : items, page, hasNext);
    }

    private boolean validBound(BigDecimal value) {
        return value == null || value.scale() <= 2 && (value.signum() == 0 || MarketItemService.validPrice(value));
    }

    @ExceptionHandler(DataAccessException.class)
    ProblemDetail handleDatabaseError() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, "暂时无法读取商品，请稍后重试。");
    }

    public record CatalogPage(List<CatalogItem> items, int page, boolean hasNext) {}
}
