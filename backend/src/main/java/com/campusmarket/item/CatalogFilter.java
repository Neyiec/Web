package com.campusmarket.item;

import java.math.BigDecimal;

record CatalogFilter(String keyword, String category, String saleType, BigDecimal minPrice, BigDecimal maxPrice,
                     String sort, long offset, int limit) {
}
