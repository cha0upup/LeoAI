package org.leo.service.user;

import org.leo.core.entity.User;

import static org.leo.service.user.UserService.PRIVILEGE_ADMIN;
import static org.leo.service.user.UserService.PRIVILEGE_LEADER;
import static org.leo.service.user.UserService.PRIVILEGE_NORMAL;

/** 账号字段的共享规则。 */
public final class UserAccountPolicy {
    /** Web 接口共用字段长度上限；各入口仍按自身规则处理空白和格式。 */
    public static final int MAX_USERNAME_LENGTH = 100;
    public static final int MAX_EMAIL_LENGTH = 100;
    public static final int MAX_PHONE_LENGTH = 20;

    static final String BUILT_IN_ADMIN = "admin";
    private static final int STATUS_DISABLED = 0;
    private static final int STATUS_ENABLED = 1;

    private UserAccountPolicy() {
    }

    public static String normalizePrivilege(String privilege) {
        if (PRIVILEGE_ADMIN.equals(privilege)) return PRIVILEGE_ADMIN;
        if (PRIVILEGE_LEADER.equals(privilege)) return PRIVILEGE_LEADER;
        return PRIVILEGE_NORMAL;
    }

    public static boolean isValidStatus(int status) {
        return status == STATUS_DISABLED || status == STATUS_ENABLED;
    }

    public static int normalizeStatus(Integer status, Integer fallback) {
        if (status == null) return fallback != null ? fallback : STATUS_ENABLED;
        if (!isValidStatus(status)) throw new IllegalArgumentException("status 仅接受整数 0 或 1");
        return status;
    }

    /** 读取已有账号时须明确标记为启用，不沿用新增账号时的默认值。 */
    public static boolean isEnabled(User user) {
        return user != null && Integer.valueOf(STATUS_ENABLED).equals(user.getStatus());
    }

    public static boolean isBuiltInAdmin(User user) {
        return user != null && (BUILT_IN_ADMIN.equals(user.getUserId()) || BUILT_IN_ADMIN.equals(user.getUserName()));
    }
}
