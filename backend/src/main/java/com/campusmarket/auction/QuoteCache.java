package com.campusmarket.auction;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 拍卖行情的 Redis 缓存（【优化-23 · 已落地】）。
 *
 * <p>改之前 key 的拼法散在 {@code AuctionQuoteController} 里，出价成功后想主动失效都没法下手 ——
 * 只能靠 3 秒 TTL 自然过期，于是出价的人要盯着旧价格 3 秒。现在 key 只有这一个出口：
 * <ul>
 *   <li>{@link #find} 读缓存，缺失/过期/JSON 坏了都返回 null（当缓存不存在处理）；</li>
 *   <li>{@link #put} 写缓存，TTL 由调用方给；</li>
 *   <li>{@link #evict} 主动失效，出价成功后调用。</li>
 * </ul>
 *
 * <p>为什么保留 TTL 还加主动失效：TTL 是兜底（防止漏删导致一直脏），
 * 主动失效是为了"自己的出价立刻可见"。两者不是二选一。
 *
 * <p>Redis 故障时所有方法都静默降级 —— 行情只用于展示，读不到就回数据库，
 * 不该因为缓存挂了让拍卖接口 500。
 */
@Component
public class QuoteCache {
    /** key 前缀：campus-market:auction-quote:{itemId}。 */
    private static final String PREFIX = "campus-market:auction-quote:";
    /** 兜底 TTL，主动失效没覆盖到的路径最多脏这么久。 */
    public static final Duration TTL = Duration.ofSeconds(3);

    private final StringRedisTemplate redis;
    private final ObjectMapper json;

    public QuoteCache(StringRedisTemplate redis, ObjectMapper json) {
        this.redis = redis;
        this.json = json;
    }

    /** 读缓存；未命中、已过期（按 endsAt 判断）、解析失败都返回 null。 */
    public AuctionQuoteController.Quote find(long itemId) {
        try {
            String value = redis.opsForValue().get(key(itemId));
            if (value == null) {
                return null;
            }
            AuctionQuoteController.Quote cached = json.readValue(value, AuctionQuoteController.Quote.class);
            return cached.getEndsAt() == null || cached.getEndsAt().isBefore(LocalDateTime.now(ZoneOffset.UTC))
                    ? null : cached;
        } catch (DataAccessException | JsonProcessingException ignored) {
            return null;
        }
    }

    public void put(long itemId, AuctionQuoteController.Quote quote) {
        try {
            redis.opsForValue().set(key(itemId), json.writeValueAsString(quote), TTL);
        } catch (DataAccessException | JsonProcessingException ignored) {
            // 缓存只影响展示，写失败就算了。
        }
    }

    /** 出价/结算后主动失效，让下一次读直接回源。 */
    public void evict(long itemId) {
        try {
            redis.delete(key(itemId));
        } catch (DataAccessException ignored) {
            // 同上：删不掉就等 TTL 自然过期。
        }
    }

    private String key(long itemId) {
        return PREFIX + itemId;
    }
}
