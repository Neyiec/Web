package com.campusmarket.item;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface CatalogMapper {
    @Select("""
            <script>
            SELECT i.id, i.title, i.category, i.campus, i.condition_code, i.sale_type,
                   COALESCE(i.price, a.highest_price, a.start_price) AS display_price,
                   (a.highest_price IS NOT NULL) AS has_bids,
                   (COALESCE(JSON_LENGTH(i.image_keys),0) > 0) AS has_image
            FROM items i
            JOIN item_reviews r
                ON r.item_id = i.id AND r.item_version = i.version AND r.decision = 'APPROVED'
            LEFT JOIN auctions a
                ON a.open_item_id = i.id AND a.status = 'OPEN' AND a.ends_at > UTC_TIMESTAMP(3)
            WHERE ((i.sale_type = 'FIXED_PRICE' AND i.status = 'ON_SALE')
                OR (i.sale_type = 'AUCTION' AND i.status = 'AUCTIONING' AND a.id IS NOT NULL))
            <if test="category != ''">AND i.category = #{category}</if>
            <if test="keyword != ''">
                AND (LOCATE(#{keyword}, i.title) > 0 OR LOCATE(#{keyword}, i.campus) > 0)
            </if>
            <if test="saleType != ''">AND i.sale_type = #{saleType}</if>
            <if test="minPrice != null">AND COALESCE(i.price, a.highest_price, a.start_price) &gt;= #{minPrice}</if>
            <if test="maxPrice != null">AND COALESCE(i.price, a.highest_price, a.start_price) &lt;= #{maxPrice}</if>
            ORDER BY
            <choose>
                <when test='sort == "price-asc"'>display_price ASC,</when>
                <when test='sort == "price-desc"'>display_price DESC,</when>
            </choose>
            i.published_at DESC, i.id DESC
            LIMIT #{limit} OFFSET #{offset}
            </script>
            """)
    List<CatalogItem> findPublicItems(CatalogFilter filter);
}
