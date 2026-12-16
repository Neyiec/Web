package com.campusmarket.security;

import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.campusmarket.account.AccountIdentityMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class LoginSessions {
    public static final String COOKIE = "MARKET_SESSION";
    public static final Duration LIFETIME = Duration.ofHours(24);
    private static final String ISSUER = "campus-market";
    private static final String AUDIENCE = "campus-market-web";
    private static final RedisScript<Long> DELETE_IF_CURRENT = RedisScript.of("""
            if redis.call('GET', KEYS[1]) == ARGV[1] then
                return redis.call('DEL', KEYS[1])
            end
            return 0
            """, Long.class);

    private final AccountIdentityMapper accounts;
    private final StringRedisTemplate redis;
    private final NimbusJwtEncoder encoder;
    private final NimbusJwtDecoder decoder;

    public LoginSessions(AccountIdentityMapper accounts, StringRedisTemplate redis,
                         @Value("${app.auth.jwt-secret}") String secret) {
        this.accounts = accounts;
        this.redis = redis;
        if (secret.isBlank()) {
            encoder = null;
            decoder = null;
            return;
        }
        byte[] bytes = Base64.getDecoder().decode(secret);
        if (bytes.length < 32) {
            throw new IllegalArgumentException("APP_JWT_SECRET must encode at least 32 bytes");
        }
        SecretKey key = new SecretKeySpec(bytes, "HmacSHA256");
        encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
        decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithValidators(
                new JwtIssuerValidator(ISSUER),
                new JwtClaimValidator<List<String>>("aud", audience -> audience != null && audience.contains(AUDIENCE))));
    }

    public String issue(long accountId) {
        if (encoder == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "登录服务尚未配置签名密钥。");
        }
        String sessionId = UUID.randomUUID().toString();
        Instant issuedAt = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer(ISSUER).subject(Long.toString(accountId)).id(sessionId)
                .audience(List.of(AUDIENCE)).issuedAt(issuedAt).expiresAt(issuedAt.plus(LIFETIME)).build();
        String token = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
        /*
         * 【说明-15 · 设计取舍，不是 bug】这一行 set() 直接覆盖 Redis 里的 sessionId，
         * 等于"后登录的踢掉先登录的"——同一账号全平台只能有一个会话。
         *
         * 单机课程设计这样完全够用，而且好演示（"换台设备登录，另一台就掉线了"）。
         * 但如果想改成支持多端同时在线，这是一道很典型的练习：
         *   value 从 String 换成 Set：SADD campus-market:session:{id} {sessionId} + EXPIRE；
         *   isCurrent 从 equals 换成 SISMEMBER；
         *   revoke 从 DEL 换成 SREM（注意别再需要那段 Lua）；
         *   但会话过期就不好靠 EXPIRE 兜底了 —— 得自己记录每个 sessionId 的过期时间，
         *   或者用 sorted set（score 存过期时间戳），定期 ZREMRANGEBYSCORE 清理。
         * 难点在"集合级 TTL 无法按元素过期"，能自己想到这一层，说明你真的理解了 Redis 的数据结构。
         */
        redis.opsForValue().set(key(accountId), sessionId, LIFETIME);
        return token;
    }

    public MarketPrincipal authenticate(String token) {
        if (decoder == null) {
            return null;
        }
        try {
            Jwt jwt = decoder.decode(token);
            long id = Long.parseLong(jwt.getSubject());
            /*
             * 【优化-16 · 已落地】三次外部访问降到两次。
             *
             * 原来：activeNickname（MySQL）+ roles（MySQL）+ isCurrent（Redis）。
             * 现在：activeProfile（一条 JOIN + GROUP_CONCAT）+ isCurrent（Redis）。
             * 顺带解决了另一个隐患 —— "昵称查到了但角色查询失败"这种中间态不存在了，
             * 要么拿到完整资料，要么认为认证失败。
             *
             * 剩下那次 Redis 不能省：它承载的是"这个 sessionId 是否仍然有效"，
             * 也就是单会话策略下的踢人能力，不是缓存能替代的。
             *
             * 想再快一步（方向 3）：给 MarketPrincipal 加 5 秒本地缓存（Caffeine），
             * 代价是改角色/踢人最多延迟 5 秒，必须在代码里写清楚这个取舍。现在没必要。
             */
            AccountIdentityMapper.Profile profile = accounts.activeProfile(id);
            if (profile == null || jwt.getId() == null || jwt.getExpiresAt() == null) {
                return null;
            }
            MarketPrincipal identity = new MarketPrincipal(id, profile.getNickname(), profile.roleList(),
                    jwt.getId(), jwt.getExpiresAt());
            return isCurrent(identity) ? identity : null;
        } catch (JwtException | IllegalArgumentException ex) {
            return null;
        }
    }

    public boolean isCurrent(MarketPrincipal identity) {
        return Instant.now().isBefore(identity.getExpiresAt())
                && identity.getSessionId().equals(redis.opsForValue().get(key(identity.getId())));
    }

    public boolean mayReceive(MarketPrincipal identity) {
        if (!isCurrent(identity)) {
            return false;
        }
        AccountIdentityMapper.Profile profile = accounts.activeProfile(identity.getId());
        return profile != null && profile.roleList().contains("STUDENT");
    }

    public void revoke(MarketPrincipal identity) {
        redis.execute(DELETE_IF_CURRENT, List.of(key(identity.getId())), identity.getSessionId());
    }

    private String key(long accountId) {
        return "campus-market:session:" + accountId;
    }
}
