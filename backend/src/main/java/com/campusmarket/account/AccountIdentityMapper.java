package com.campusmarket.account;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import lombok.Data;

@Mapper
public interface AccountIdentityMapper {
    @Select("SELECT id, password_hash FROM users WHERE phone = #{phone} AND status = 'ACTIVE'")
    Credentials credentials(String phone);

    @Select("SELECT nickname FROM users WHERE id = #{id} AND status = 'ACTIVE'")
    String activeNickname(long id);

    @Select("""
            SELECT r.code FROM roles r JOIN user_roles ur ON ur.role_id = r.id
            WHERE ur.user_id = #{id}
            """)
    List<String> roles(long id);

    /**
     * 一次查询拿到昵称 + 角色（【优化-16 · 已落地】）。
     *
     * <p>以前认证要打三次外部存储：{@code activeNickname}（MySQL）+ {@code roles}（MySQL）
     * + {@code isCurrent}（Redis）。前两条合成一条 JOIN，省掉一次往返。
     *
     * <p>为什么不干脆把 roles 塞进 JWT：那样改角色/踢人要等 token 过期才生效，
     * 是更糟的取舍 —— 认证链路的价值就是"每次都能反映数据库的真实状态"。
     *
     * <p>{@code GROUP_CONCAT} 的默认长度上限是 1024 字节，角色名都很短，
     * 一个用户撑不到上限；真到那一天，正确做法是加 {@code SET SESSION group_concat_max_len}
     * 或者改成「一次查角色、一次查用户」两条 SQL —— 但别把 roles 放进 JWT。
     *
     * <p>用户不存在或已禁用时返回 null（LEFT JOIN + WHERE status='ACTIVE' 保证这一点）。
     */
    @Select("""
            SELECT u.nickname, GROUP_CONCAT(r.code) AS roles
            FROM users u
            LEFT JOIN user_roles ur ON ur.user_id = u.id
            LEFT JOIN roles r ON r.id = ur.role_id
            WHERE u.id = #{id} AND u.status = 'ACTIVE'
            GROUP BY u.id, u.nickname
            """)
    Profile activeProfile(long id);

    /** 登录校验用的凭据。只允许在 account 包内流转，不要直接返回给前端。 */
    @Data
    static class Credentials {
        private long id;
        private String passwordHash;
    }

    /**
     * 认证时一次查询拿到的资料。
     *
     * <p>{@link #roles} 是 {@code GROUP_CONCAT} 拼出来的字符串（如 {@code "STUDENT,ADMIN"}），
     * 转成 List 的逻辑放在这里，避免调用方各自 split（split 写错就会出现
     * "明明有 ADMIN 角色却判不出来"这种极难查的问题）。
     */
    @Data
    static class Profile {
        private String nickname;
        private String roles;

        public List<String> roleList() {
            if (roles == null || roles.isBlank()) {
                return List.of();
            }
            return java.util.Arrays.stream(roles.split(","))
                    .map(String::strip)
                    .filter(code -> !code.isEmpty())
                    .toList();
        }
    }
}
