package com.campusmarket.security;

import java.security.Principal;
import java.time.Instant;
import java.util.List;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;

/**
 * 登录用户的安全上下文。由 SessionFilter 验签成功后写入 SecurityContext，
 * 控制器用 @AuthenticationPrincipal 注入。
 *
 * 说明：实现了 Principal，getName() 必须返回"能唯一标识用户"的值（这里用 id）。
 * 日志、审计、WebSocket 握手都靠它区分用户，别改成 nickname。
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class MarketPrincipal implements Principal {
    private long id;
    private String nickname;
    private List<String> roles;
    private String sessionId;
    private Instant expiresAt;

    @Override
    public String getName() {
        return Long.toString(id);
    }
}
