package com.campusmarket.security;

import java.io.IOException;
import java.util.List;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import com.campusmarket.common.JsonErrors;
import com.fasterxml.jackson.databind.ObjectMapper;

final class SessionFilter extends OncePerRequestFilter {
    /*
     * 【认证链路 · 这个过滤器在干什么】
     *
     * 职责只有一个：把请求里的凭证变成 SecurityContext 里的身份，让后面的 @PreAuthorize /
     * authorizeHttpRequests / @AuthenticationPrincipal 能拿到人。
     *
     * 为什么不直接用 Spring Security 的 oauth2ResourceServer().jwt() 自动配置？
     *   因为那套内置的 BearerTokenResolver 只认 Authorization: Bearer 头。
     *   本项目的 JWT 在 Cookie 里，标准配置根本读不到 —— 要么自定义 BearerTokenResolver，
     *   要么像这里一样手写过滤器。当前写法更直白：读 Cookie → 验签 → 查 Redis → 塞上下文。
     *   换成 Bearer 方案后，第 33–54 行可以整段删掉，改用 oauth2ResourceServer 自动配置。
     *
     * 注意两个细节：
     *   1) 认不出身份时"什么都不做"（不抛异常），直接放行。这样公开接口照常访问，
     *      需要登录的接口由后面的 authorizeHttpRequests 抛 401 —— 一个判断点，不是两个。
     *   2) Redis 挂了会抛 DataAccessException，这里单独兜成 503 而不是 500：
     *      "服务暂时不可用"比"服务器内部错误"更准确，也告诉用户稍后重试就行。
     */
    private final LoginSessions sessions;
    private final ObjectMapper json;

    SessionFilter(LoginSessions sessions, ObjectMapper json) {
        this.sessions = sessions;
        this.json = json;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (!LoginSessions.COOKIE.equals(cookie.getName())) {
                    continue;
                }
                try {
                    MarketPrincipal identity = sessions.authenticate(cookie.getValue());
                    if (identity != null) {
                        List<SimpleGrantedAuthority> authorities = identity.getRoles().stream()
                                .map(role -> new SimpleGrantedAuthority("ROLE_" + role)).toList();
                        SecurityContext context = SecurityContextHolder.createEmptyContext();
                        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                                identity, null, authorities));
                        SecurityContextHolder.setContext(context);
                    }
                } catch (DataAccessException ex) {
                    JsonErrors.write(json, response, HttpStatus.SERVICE_UNAVAILABLE.value(), "服务暂时不可用，请稍后重试。");
                    return;
                }
                break;
            }
        }
        chain.doFilter(request, response);
    }
}
