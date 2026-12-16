package com.campusmarket.account;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import com.campusmarket.common.Result;
import com.campusmarket.security.LoginSessions;
import com.campusmarket.security.MarketPrincipal;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;

@RestController
@RequestMapping("/api/auth")
public class LoginController {
    private final AccountIdentityMapper accounts;
    private final PasswordEncoder passwords;
    private final LoginSessions sessions;
    private final String dummyHash;

    public LoginController(AccountIdentityMapper accounts, PasswordEncoder passwords, LoginSessions sessions) {
        this.accounts = accounts;
        this.passwords = passwords;
        this.sessions = sessions;
        this.dummyHash = passwords.encode(java.util.UUID.randomUUID().toString());
    }

    @PostMapping("/login")
    public ResponseEntity<Result<AccountView>> login(@RequestBody LoginRequest input, HttpServletRequest request) {
        String phone = RegistrationService.normalizePhone(input.getPhone());
        String password = input.getPassword();
        if (password == null || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw incorrectCredentials();
        }
        AccountIdentityMapper.Credentials account = accounts.credentials(phone);
        if (!passwords.matches(password, account == null ? dummyHash : account.getPasswordHash()) || account == null) {
            throw incorrectCredentials();
        }
        String nickname = accounts.activeNickname(account.getId());
        if (nickname == null) {
            throw incorrectCredentials();
        }
        AccountView view = new AccountView(account.getId(), nickname, accounts.roles(account.getId()));
        String cookie = cookie(sessions.issue(account.getId()), LoginSessions.LIFETIME, request);
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, cookie).body(Result.ok(view));
    }

    @GetMapping("/me")
    public Result<AccountView> me(@AuthenticationPrincipal MarketPrincipal identity) {
        return Result.ok(new AccountView(identity.getId(), identity.getNickname(), identity.getRoles()));
    }

    @PostMapping("/logout")
    public ResponseEntity<Result<Void>> logout(@AuthenticationPrincipal MarketPrincipal identity,
                                               HttpServletRequest request) {
        sessions.revoke(identity);
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO, request))
                .body(Result.ok());
    }

    /*
     * 【认证链路 · 这四个 Cookie 属性各自防什么，少一个都不行】
     *
     *   httpOnly(true)  → JS 读不到（document.cookie 里没有它），XSS 拿不走凭证。
     *                     代价：前端不能自己判断"是否已登录"，必须调 /api/auth/me。
     *   secure(...)     → 只在 HTTPS 下发送，防同一个 Wi-Fi 下被嗅探。
     *                     这里用 request.isSecure() 而不是写死 true：本地 http 开发时仍能登录，
     *                     上 HTTPS 后自动生效。写死 true 会导致 localhost 调试直接登不上。
     *   sameSite("Lax") → 跨站的 POST 不带 Cookie，挡住绝大多数 CSRF；
     *                     用 Lax 而不是 Strict，是为了"从别的站点点链接进来"时仍保持登录态。
     *   path("/")       → 全站生效。只在 /api 下设置的话，/ws 握手会带不上 Cookie。
     *   maxAge(lifetime)→ 浏览器侧过期时间，和 JWT 的 exp、Redis 的 TTL 三者保持一致（24h）。
     *                     三处任何一处更短，用户就会遇到"看起来还在登录但请求已 401"。
     *
     * 退出登录时传 value="" + Duration.ZERO，即删除 Cookie。
     * 但只有服务端同时删了 Redis 里的会话（sessions.revoke）才算真正退出 ——
     * 否则 Cookie 删了，token 被别人复制走仍然有效。
     */
    private String cookie(String value, Duration lifetime, HttpServletRequest request) {
        return ResponseCookie.from(LoginSessions.COOKIE, value).httpOnly(true).secure(request.isSecure())
                .sameSite("Lax").path("/").maxAge(lifetime).build().toString();
    }

    private ResponseStatusException incorrectCredentials() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "手机号或密码错误。");
    }

    /** 返回给前端的账号信息。 */
    @Data
    @AllArgsConstructor
    @NoArgsConstructor
    public static class AccountView {
        private long id;
        private String nickname;
        private List<String> roles;
    }

    /** 登录请求体。 */
    @Data
    public static class LoginRequest {
        private String phone;
        private String password;
    }
}
