package com.campusmarket.account;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class RegistrationService {
    /**
     * 【优化-14 · 已落地】正则从"内联魔法字符"变成有名字的常量。
     *
     * 规则一句话就能说清：中国大陆手机号 11 位、1 开头、第二位 3-9。
     * 预编译成 Pattern 也避免了每次调用都重新编译（注册接口 QPS 不高，
     * 但这是"顺手就做对"的成本，没有理由不做）。
     */
    private static final Pattern MAINLAND_MOBILE = Pattern.compile("1[3-9][0-9]{9}");
    /** E.164 国际号码：+ 号开头，1-15 位数字。 */
    private static final Pattern E164 = Pattern.compile("\\+[1-9][0-9]{1,14}");
    private static final String MAINLAND_PREFIX = "+86";

    /**
     * 【BUG-13】常见弱口令黑名单（只放最典型的几十个，够用即可）。
     *
     * 为什么只放短名单：真正的黑名单是 top 10 万级别的字典，课程项目没必要。
     * 这里的作用是"挡住最蠢的几个"，同时让答辩时能讲清"黑名单 vs 复杂度规则"的分工 ——
     * 复杂度规则挡不住 {@code Password1}（它满足大小写+数字），黑名单能。
     */
    private static final Set<String> WEAK_PASSWORDS = Set.of(
            "password", "password1", "passw0rd", "12345678", "123456789", "11111111", "00000000",
            "88888888", "qwertyui", "qwerty123", "abc12345", "iloveyou", "admin123", "woaini1314");

    private final AccountMapper accounts;
    private final PasswordEncoder passwords;

    public RegistrationService(AccountMapper accounts, PasswordEncoder passwords) {
        this.accounts = accounts;
        this.passwords = passwords;
    }

    @Transactional
    public void register(String phone, String nickname, String password) {
        String normalizedPhone = normalizePhone(phone);
        String displayName = nickname == null ? "" : nickname.strip();
        if (displayName.isEmpty() || displayName.codePointCount(0, displayName.length()) > 40) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "昵称须为 1 至 40 个字符。");
        }
        validatePassword(password, normalizedPhone);

        try {
            accounts.createUser(normalizedPhone, passwords.encode(password), displayName);
        } catch (DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该手机号已注册。");
        }

        if (accounts.grantStudentRole(normalizedPhone) != 1) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "学生角色尚未初始化。");
        }
    }

    /**
     * 【BUG-13 · 已落地】密码强度校验。
     *
     * 改之前只有"长度 + 72 字节"，于是 {@code 11111111}、{@code password} 都能注册成功。
     *
     * 规则（顺序有讲究，先命中的提示最具体）：
     * <ol>
     *   <li>非空 + 至少 8 个字符 —— 长度是第一优先级，NIST 也是这个结论；</li>
     *   <li>UTF-8 不超过 72 字节 —— 这不是业务规则，是 BCrypt 的硬上限
     *       （超出会被静默截断，等于后 60 个字符根本不起作用），所以**不能**挪进配置文件；</li>
     *   <li>不得与手机号相同（含去掉 +86 的写法）；</li>
     *   <li>不得在弱口令黑名单里（{@code 11111111}、{@code 12345678} 这类）；</li>
     *   <li>字母 / 数字 / 符号三类里至少两类 —— 挡掉"纯数字""纯字母"。</li>
     * </ol>
     *
     * 有意**不**要求"必须大写+小写+特殊字符+定期更换"：那是过时做法（NIST SP 800-63B 已不推荐），
     * 实际效果是把用户逼成 {@code Password1!} 这种更差的口令。长度优先于复杂度。
     *
     * 提示语按失败原因分开：{@code 11111111} 得到"过于常见"，纯数字的 {@code 8888888} 得到
     * "需同时包含字母和数字"，与手机号相同的得到"不能与手机号相同" —— 用户知道该改什么。
     */
    private void validatePassword(String password, String normalizedPhone) {
        if (password == null || password.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请输入密码。");
        }
        if (password.codePointCount(0, password.length()) < 8) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "密码至少 8 个字符。");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "密码过长，UTF-8 编码最多 72 字节。");
        }
        if (password.equals(normalizedPhone) || password.equals(stripPrefix(normalizedPhone))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "密码不能与手机号相同。");
        }
        if (WEAK_PASSWORDS.contains(password.toLowerCase(Locale.ROOT))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "该密码过于常见，请换一个。");
        }
        if (characterClasses(password) < 2) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "密码需同时包含字母和数字（或符号）。");
        }
    }

    /** 数一数包含了字母 / 数字 / 其他符号中的几类。 */
    private int characterClasses(String password) {
        boolean letter = false;
        boolean digit = false;
        boolean other = false;
        for (int index = 0; index < password.length(); index++) {
            char current = password.charAt(index);
            if (Character.isLetter(current)) {
                letter = true;
            } else if (Character.isDigit(current)) {
                digit = true;
            } else {
                other = true;
            }
        }
        return (letter ? 1 : 0) + (digit ? 1 : 0) + (other ? 1 : 0);
    }

    private String stripPrefix(String normalizedPhone) {
        return normalizedPhone.startsWith(MAINLAND_PREFIX)
                ? normalizedPhone.substring(MAINLAND_PREFIX.length())
                : normalizedPhone;
    }

    /**
     * 手机号归一化（【优化-14 · 已落地】）。
     *
     * <p>原来是两条内联正则，其中一条用负向前瞻同时承担"匹配"和"排除"两个职责：
     * {@code \+86(?!1[3-9][0-9]{9}$).*} —— 读的人得先在心里跑一遍 NFA 才敢改。
     * 现在拆成三步线性逻辑，每步都能单独断言：
     * <ol>
     *   <li>去空格；</li>
     *   <li>以 {@code +86} 开头 → 后面的部分必须是大陆手机号，否则 400；</li>
     *   <li>否则：大陆手机号 → 补 {@code +86}；合法 E.164 → 原样返回；其余 400。</li>
     * </ol>
     *
     * <p>四个边界用例（有 JUnit 环境时可以直接照抄）：
     * {@code 13800000000} → {@code +8613800000000}；{@code +8613800000000} → 原样；
     * {@code +861234} → 400；{@code 12345} → 400。
     */
    static String normalizePhone(String phone) {
        String value = phone == null ? "" : phone.strip();
        if (value.startsWith(MAINLAND_PREFIX)) {
            String rest = value.substring(MAINLAND_PREFIX.length());
            if (!MAINLAND_MOBILE.matcher(rest).matches()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请输入有效的手机号。");
            }
            return MAINLAND_PREFIX + rest;
        }
        if (MAINLAND_MOBILE.matcher(value).matches()) {
            return MAINLAND_PREFIX + value;
        }
        if (E164.matcher(value).matches()) {
            return value;
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请输入有效的手机号。");
    }
}
