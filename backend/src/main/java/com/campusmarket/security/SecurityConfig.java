package com.campusmarket.security;

import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;

import com.campusmarket.common.JsonErrors;
import com.fasterxml.jackson.databind.ObjectMapper;

@Configuration
public class SecurityConfig {
    /*
     * ═══════════════════════════════════════════════════════════════════════
     * 【认证链路 · 为什么是 Cookie + JWT + Redis】先读这段，再看代码
     * ═══════════════════════════════════════════════════════════════════════
     *
     * 一句话：登录态是 JWT，装在 HttpOnly Cookie 里传，再用 Redis 换掉"不能主动作废"这个缺点。
     *
     * 1) JWT 与 Cookie 不是二选一
     *    JWT 是"凭证的内容"，Cookie 是"运送凭证的容器"。同一个 JWT 放 Cookie 或放
     *    Authorization: Bearer 头里，签发和验签代码完全一样，差别只在"谁负责发出去、JS 能不能读到"。
     *
     * 2) 为什么用 HttpOnly Cookie（见 LoginController.cookie()）
     *    - 防 XSS 窃取：document.cookie 读不到，被注入的脚本拿不走凭证。
     *      二手平台有大量用户生成文本（标题/描述/聊天），XSS 面不小，localStorage 方案太敞。
     *    - WebSocket 握手只能靠 Cookie：浏览器原生 WebSocket API 不支持自定义请求头，
     *      /ws 若要传 Bearer token 只能塞进 URL 查询串（会进 access log 和浏览器历史）。
     *      见 MarketSocket.identity()，它直接依赖 socket.getPrincipal()。
     *
     * 3) 用 Cookie 的代价：必须防 CSRF
     *    Cookie 由浏览器自动携带，别的站点诱导用户发请求也会带上。所以这里配了两道：
     *    - sameSite=Lax（在 LoginController 里）：跨站 POST 不带 Cookie；
     *    - CookieCsrfTokenRepository（下面第 27 行）+ 前端 X-XSRF-TOKEN 请求头：双提交校验。
     *    这不是多余，是 Cookie 方案的必付成本。改用 Bearer Token 才能把 CSRF 整个关掉。
     *
     * 4) 既然 JWT 无状态，为什么还要 Redis？
     *    纯 JWT 签出去就收不回，只有"等过期"和"换密钥（全站掉线）"两种失效方式。
     *    用户点"退出登录"后，那枚 token 在别人手里仍可用满 24 小时 —— 这不可接受。
     *    所以 LoginSessions 把 jti 写进 Redis，每次请求比对：
     *      - logout 删 key → 立即失效；
     *      - 同账号再次登录覆盖 key → 后登录踢掉先登录（单会话）；
     *      - 账号被禁用 → activeNickname 为 null → 立即失效。
     *    结论：本项目本质是"JWT 编码的会话"，不是"无状态 JWT"。
     *    代价是每请求多一次 Redis 往返、Redis 成为关键依赖；收益是能踢人、能立刻退出。
     *    这两个方案的取舍见 docs/API.md 第 2 节。
     *
     * 5) 关于"能不能改成 Bearer Token"：评估过，已决定不改（见 docs/API.md 2.5 对比表）。
     *    真到要看改动面时，一共五处，漏一处就 401：
     *    LoginController.login（token 放响应体，不再 Set-Cookie）
     *    SessionFilter（读 Authorization 头，不再遍历 Cookie）
     *    这里（csrf.disable()）
     *    fronted/src/api/request.js（存 token、加头）
     *    难点在 WebSocket 握手，见上面第 2 点。
     *    记住改完会同时丢掉"防 XSS 窃取"和"WebSocket 免改造"两项，唯一收益是省掉 CSRF。
     *
     * ═══════════════════════════════════════════════════════════════════════
     */
    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, LoginSessions sessions, ObjectMapper json)
            throws Exception {
        // 认证、授权和 CSRF 校验都在控制器之前失败，需要自己写出统一的 Result 结构。
        return http
                // STATELESS：不使用 HttpSession，身份完全由每请求的 JWT 重建。
                // 注意这跟"用不用 Redis"是两件事：这里禁的是 Servlet 会话，Redis 是业务层自己管的。
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // 双提交校验：令牌同时放 Cookie（XSRF-TOKEN）和请求头（X-XSRF-TOKEN），两边一致才放行。
                // 攻击者的站点能诱导浏览器带 Cookie，但读不到 Cookie 的值，也就伪造不出请求头。
                .csrf(csrf -> csrf.csrfTokenRepository(new CookieCsrfTokenRepository()))
                // 放在 AnonymousAuthenticationFilter 之前：先把 Cookie 解析成 SecurityContext，
                // 后面 authorizeHttpRequests 的规则才有身份可判。顺序错了这里会全程 401/403。
                .addFilterBefore(new SessionFilter(sessions, json), AnonymousAuthenticationFilter.class)
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, error) ->
                                JsonErrors.write(json, response, HttpStatus.UNAUTHORIZED.value(), "请先登录后再操作。"))
                        .accessDeniedHandler((request, response, error) ->
                                JsonErrors.write(json, response, HttpStatus.FORBIDDEN.value(), "当前账号没有权限，或请求已失效。")))
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/health", "/api/items", "/api/items/search", "/api/items/{id}",
                                "/api/items/{id}/image", "/api/items/{id}/quote").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/auth/csrf").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/register", "/api/auth/login").permitAll()
                        .requestMatchers("/api/auth/me", "/api/auth/logout").authenticated()
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .requestMatchers("/api/seller/**", "/api/reservations/**", "/api/auctions/**",
                                "/api/conversations/**", "/ws").hasRole("STUDENT")
                        .anyRequest().denyAll())
                .build();
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
